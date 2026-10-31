package com.studycrew.studyBoard.ai.ratelimit;

import com.studycrew.studyBoard.ai.StudyRecommender;
import com.studycrew.studyBoard.ai.StudySearchTool;
import com.studycrew.studyBoard.ai.vector.StudyPostVectorService;
import com.studycrew.studyBoard.entity.User;
import com.studycrew.studyBoard.jwt.JWTUtil;
import com.studycrew.studyBoard.repository.UserRepository;
import com.studycrew.studyBoard.service.RefreshService;
import com.studycrew.studyBoard.support.RedisTestSupport;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * JWT 인증부터 Redis 판정, HTTP 응답까지 전체 경로를 검증한다. Gemini는 호출하지 않는다.
 * AI 검색 컨트롤러는 local·dev 프로파일에서만 등록되므로 local 프로파일을 켠다.
 * application-local.yml은 git에서 제외되어 없을 수 있으므로 필요한 값을 모두 여기서 지정한다.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://localhost:3306/studycrewdb_ratelimit_test?createDatabaseIfNotExist=true"
                + "&allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=Asia/Seoul&characterEncoding=UTF-8",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.username=root", "spring.datasource.password=passwd",
        "spring.jwt.secret=rate-limit-test-secret-key-0123456789",
        "S3_ACCESS_KEY=test", "S3_SECRET_KEY=test",
        "GEMINI_API_KEY=test-key",
        "app.vector.enabled=true",
        "app.vector.qdrant-host=localhost",
        "app.vector.qdrant-grpc-port=6334",
        "app.vector.collection=study_posts_ratelimit_test",
        "app.vector.dimensions=8",
        "app.vector.embedding-model=test-model",
        "app.vector.gemini-api-key=test-key",
        "app.vector.sync.poll-interval-ms=3600000",
        "app.ai.rate-limit.user-per-minute=2",
        "app.ai.rate-limit.user-per-day=20",
        "app.ai.rate-limit.global-per-minute=100",
        "app.ai.rate-limit.global-per-day=250"
})
@ActiveProfiles("local")
@AutoConfigureMockMvc
@Testcontainers
class AiSearchRateLimitApiIntegrationTest {

    private static final String USER = "user@test.com";
    private static final String LOGIN_USER = "login@test.com";
    private static final String PASSWORD = "password1234";
    private static final String REFRESH_KEY = "refresh:u:" + LOGIN_USER;
    private static final String BODY = "{\"message\":\"Java 스터디 찾아줘\"}";

    @Container
    static final GenericContainer<?> redisContainer = RedisTestSupport.redisContainer();

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redisContainer::getHost);
        registry.add("spring.data.redis.port", () -> redisContainer.getMappedPort(RedisTestSupport.REDIS_PORT));
    }

    @Autowired MockMvc mockMvc;
    @Autowired JWTUtil jwtUtil;
    @Autowired StringRedisTemplate redis;
    @Autowired RefreshService refreshService;
    @Autowired AiSearchRateLimiter rateLimiter;
    @Autowired UserRepository userRepository;
    @Autowired BCryptPasswordEncoder passwordEncoder;
    @Autowired ApplicationContext context;
    @MockitoBean StudyRecommender studyRecommender;
    @MockitoBean StudySearchTool studySearchTool;
    @MockitoBean StudyPostVectorService vectorService;

    @BeforeEach
    void setUp() {
        reset(studyRecommender, studySearchTool, vectorService);
        userRepository.deleteAll();
        redis.execute((RedisCallback<Void>) connection -> {
            connection.serverCommands().flushAll();
            return null;
        });
    }

    @Test
    void 한도_안의_요청은_기존_응답을_유지한다() throws Exception {
        aiSearch(token(USER, "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isSuccess").value(true))
                .andExpect(jsonPath("$.result.status").exists());
    }

    @Test
    void 사용자_한도를_초과하면_429와_계산된_Retry_After를_반환한다() throws Exception {
        String token = token(USER, "ROLE_USER");
        aiSearch(token).andExpect(status().isOk());
        aiSearch(token).andExpect(status().isOk());

        var response = aiSearch(token)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.isSuccess").value(false))
                .andExpect(jsonPath("$.code").value("AI4290"))
                .andExpect(jsonPath("$.result.retryAfterSeconds").isNumber())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, containsString("Retry-After")))
                .andReturn().getResponse();

        // 분당 2건이면 토큰 1개가 충전되는 데 30초가 걸린다
        assertThat(Long.parseLong(response.getHeader(HttpHeaders.RETRY_AFTER))).isBetween(1L, 30L);
        assertThat(response.getContentAsString())
                .contains("\"retryAfterSeconds\":" + response.getHeader(HttpHeaders.RETRY_AFTER));
        verify(studyRecommender, times(2)).recommend(any());
    }

    @Test
    void 전체_일일_한도를_초과하면_다른_코드의_429를_반환한다() throws Exception {
        redis.opsForValue().set("rl:ai:global:day", "250", Duration.ofHours(1));

        aiSearch(token(USER, "ROLE_USER"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("AI4291"))
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        verifyNoInteractions(studyRecommender, studySearchTool);
    }

    @Test
    void Redis_장애면_Gemini와_대체_검색_없이_Retry_After_없는_503을_반환한다() throws Exception {
        String token = token(USER, "ROLE_USER");
        aiSearch(token).andExpect(status().isOk());
        reset(studyRecommender);

        RedisTestSupport.pause(redisContainer);
        try {
            aiSearch(token)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.isSuccess").value(false))
                    .andExpect(jsonPath("$.code").value("AI5030"))
                    .andExpect(header().doesNotExist(HttpHeaders.RETRY_AFTER));
        } finally {
            RedisTestSupport.unpause(redisContainer);
        }

        verify(studyRecommender, never()).recommend(any());
        verifyNoInteractions(studySearchTool);
    }

    @Test
    void Gemini를_호출하지_않는_요청은_한도를_차감하지_않는다() throws Exception {
        String token = token(USER, "ROLE_USER");

        // 기술 조건 불명확
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/ai/search").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"message\":\"Java와 Kotlin 또는 React 스터디\"}"))
                    .andExpect(status().isOk());
        }
        // 입력 검증 실패
        mockMvc.perform(post("/api/ai/search").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"\"}"))
                .andExpect(status().isBadRequest());

        assertThat(redis.hasKey("rl:ai:global:day")).isFalse();
    }

    @Test
    void 비로그인_사용자는_AI_검색을_호출할_수_없다() throws Exception {
        mockMvc.perform(post("/api/ai/search").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());

        assertThat(redis.hasKey("rl:ai:global:day")).isFalse();
    }

    @Test
    void 일반_검색은_AI_한도_초과와_Redis_장애의_영향을_받지_않는다() throws Exception {
        redis.opsForValue().set("rl:ai:global:day", "250", Duration.ofHours(1));
        mockMvc.perform(get("/api/study-posts")).andExpect(status().isOk());

        RedisTestSupport.pause(redisContainer);
        try {
            mockMvc.perform(get("/api/study-posts")).andExpect(status().isOk());
        } finally {
            RedisTestSupport.unpause(redisContainer);
        }
    }

    @Test
    void 일반_사용자는_Vector_관리_API를_호출할_수_없다() throws Exception {
        String token = "Bearer " + token(USER, "ROLE_USER");

        mockMvc.perform(post("/api/ai/vector/index").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/ai/vector/search").param("query", "java").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isForbidden());

        verifyNoInteractions(vectorService);
    }

    @Test
    void 비로그인_사용자도_Vector_관리_API를_호출할_수_없다() throws Exception {
        mockMvc.perform(post("/api/ai/vector/index")).andExpect(status().isForbidden());

        verifyNoInteractions(vectorService);
    }

    @Test
    void 관리자는_Vector_관리_API를_호출할_수_있다() throws Exception {
        mockMvc.perform(post("/api/ai/vector/index")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("admin@test.com", "ROLE_ADMIN")))
                .andExpect(status().isOk());

        verify(vectorService).indexAll();
    }

    @Test
    void Rate_Limiter에만_전용_연결이_주입되고_인증은_기존_연결을_유지한다() {
        LettuceConnectionFactory shared = context.getBean("redisConnectionFactory", LettuceConnectionFactory.class);
        Object limiterTemplate = ReflectionTestUtils.getField(rateLimiter, "redis");

        assertThat(limiterTemplate).isSameAs(context.getBean("aiRateLimitRedisTemplate"));
        assertThat(ReflectionTestUtils.getField(refreshService, "redis")).isSameAs(context.getBean("stringRedisTemplate"));
        assertThat(redis.getConnectionFactory()).isSameAs(shared);
        assertThat(shared.getClientConfiguration().getCommandTimeout()).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void 로그인_재발급_로그아웃이_기존대로_동작한다() throws Exception {
        saveLoginUser();
        mockMvc.perform(login("wrong-password")).andExpect(status().isUnauthorized());

        String refresh = mockMvc.perform(login(PASSWORD))
                .andExpect(status().isOk())
                .andExpect(header().exists(HttpHeaders.AUTHORIZATION))
                .andReturn().getResponse().getCookie("refresh").getValue();
        assertThat(redis.opsForValue().get(REFRESH_KEY)).isEqualTo(refresh);

        Thread.sleep(1_100); // JWT 발급 시각이 초 단위라 같은 초에 재발급하면 같은 토큰이 된다
        String rotated = mockMvc.perform(reissue(refresh))
                .andExpect(status().isOk())
                .andExpect(header().exists(HttpHeaders.AUTHORIZATION))
                .andReturn().getResponse().getCookie("refresh").getValue();
        assertThat(rotated).isNotEqualTo(refresh);
        assertThat(redis.opsForValue().get(REFRESH_KEY)).isEqualTo(rotated);
        mockMvc.perform(reissue(refresh))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTH4010"));

        mockMvc.perform(post("/api/logout").cookie(new Cookie("refresh", rotated))).andExpect(status().isNoContent());
        assertThat(redis.hasKey(REFRESH_KEY)).isFalse();
        mockMvc.perform(reissue(rotated)).andExpect(status().isUnauthorized());
    }

    @Test
    void Redis_일시정지_중_AI_검색은_빠르게_503이고_인증은_대기하다가_복구_후_성공한다() throws Exception {
        saveLoginUser();
        String refresh = mockMvc.perform(login(PASSWORD)).andReturn().getResponse().getCookie("refresh").getValue();
        String token = token(LOGIN_USER, "ROLE_USER");
        reset(studyRecommender);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> reissue;
            Future<Integer> login;
            RedisTestSupport.pause(redisContainer);
            try {
                reissue = executor.submit(() -> mockMvc.perform(reissue(refresh)).andReturn().getResponse().getStatus());
                login = executor.submit(() -> mockMvc.perform(login(PASSWORD)).andReturn().getResponse().getStatus());

                long start = System.currentTimeMillis();
                aiSearch(token).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("AI5030"));
                assertThat(System.currentTimeMillis() - start).isLessThan(1_000);

                // 기존 연결은 타임아웃 60초 그대로이므로 300ms를 훨씬 넘겨도 실패하지 않고 기다린다
                Thread.sleep(1_500);
                assertThat(reissue).isNotDone();
                assertThat(login).isNotDone();
            } finally {
                RedisTestSupport.unpause(redisContainer);
            }

            assertThat(reissue.get(5, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(login.get(5, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            executor.shutdownNow();
        }

        verify(studyRecommender, never()).recommend(any());
        aiSearch(token).andExpect(status().isOk());
    }

    private void saveLoginUser() {
        userRepository.save(User.builder().email(LOGIN_USER).password(passwordEncoder.encode(PASSWORD))
                .username("로그인").nickname("로그인사용자").role("ROLE_USER").build());
    }

    private RequestBuilder login(String password) {
        return post("/api/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + LOGIN_USER + "\",\"password\":\"" + password + "\"}");
    }

    private RequestBuilder reissue(String refresh) {
        return post("/api/reissue").cookie(new Cookie("refresh", refresh));
    }

    private ResultActions aiSearch(String token) throws Exception {
        return mockMvc.perform(post("/api/ai/search")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .contentType(MediaType.APPLICATION_JSON)
                .content(BODY));
    }

    private String token(String email, String role) {
        return jwtUtil.createJwt("access", email, role, 60_000L);
    }
}
