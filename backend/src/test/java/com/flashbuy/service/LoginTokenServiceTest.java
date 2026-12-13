package com.flashbuy.service;

import com.flashbuy.common.LoginConstants;
import com.flashbuy.common.RedisKeys;
import com.flashbuy.util.RedisUtil;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class LoginTokenServiceTest {
    private final RedisUtil redis = mock(RedisUtil.class);
    private final LoginTokenService service = new LoginTokenService(redis);
    private final String token = "0123456789abcdef0123456789abcdef";

    @Test
    void issuesOpaqueTokenWithThirtyMinuteExpiry() {
        when(redis.setIfAbsent(anyString(), eq("1"), eq(LoginConstants.TTL))).thenReturn(true);
        String issued = service.issueToken(1L);
        assertThat(issued).matches("[a-f0-9]{32}");
        verify(redis).setIfAbsent(RedisKeys.loginToken(issued), "1", LoginConstants.TTL);
    }

    @Test
    void tokenCollisionRetriesWithoutOverwritingExistingSession() {
        when(redis.setIfAbsent(anyString(), eq("1"), eq(LoginConstants.TTL))).thenReturn(false, true);
        assertThat(service.issueToken(1L)).matches("[a-f0-9]{32}");
        verify(redis, times(2)).setIfAbsent(anyString(), eq("1"), eq(LoginConstants.TTL));
    }

    @Test
    void resolvesUserIdAndHandlesExpiredSession() {
        when(redis.get(RedisKeys.loginToken(token))).thenReturn("1", null);
        assertThat(service.getUserId(token)).isEqualTo(1L);
        assertThat(service.getUserId(token)).isNull();
    }

    @Test
    void malformedTokensDoNotReachRedis() {
        for (String malformed : new String[]{null, "", " ", "wrong", "../key"}) {
            assertThat(service.getUserId(malformed)).isNull();
        }
        verifyNoInteractions(redis);
    }

    @Test
    void corruptSessionIsRevoked() {
        when(redis.get(RedisKeys.loginToken(token))).thenReturn("not-an-id");
        assertThat(service.getUserId(token)).isNull();
        verify(redis).delete(RedisKeys.loginToken(token));
    }
}
