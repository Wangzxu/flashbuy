package com.flashbuy.service;

import com.flashbuy.service.impl.SeckillStockServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SeckillStockServiceTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final SeckillStockService stock = new SeckillStockServiceImpl(redis);
    private final String request = "0123456789abcdef0123456789abcdef";

    @Test
    void missingOrUnknownScriptResultRequiresReconciliation() {
        when(redis.execute(any(RedisScript.class), anyList(), eq("1"), eq(request), eq("1")))
                .thenReturn(null);
        when(redis.execute(any(RedisScript.class), anyList(), eq("1"), eq(request)))
                .thenReturn(999L);
        assertThatThrownBy(() -> stock.confirm(1L, 1L, request, 1L))
                .isInstanceOf(RedisSystemException.class).hasMessageContaining("核对本次requestId");
        assertThatThrownBy(() -> stock.release(1L, 1L, request))
                .isInstanceOf(RedisSystemException.class).hasMessageContaining("未知结果");
    }

    @Test
    void redisFailureIsPropagatedWithoutAutomaticCompensation() {
        RedisConnectionFailureException failure = new RedisConnectionFailureException("connection lost");
        when(redis.execute(any(RedisScript.class), anyList(), eq("1"), eq(request), eq("1")))
                .thenThrow(failure);
        when(redis.execute(any(RedisScript.class), anyList(), eq("1"), eq(request))).thenThrow(failure);
        assertThatThrownBy(() -> stock.confirm(1L, 1L, request, 1L)).isSameAs(failure);
        assertThatThrownBy(() -> stock.release(1L, 1L, request)).isSameAs(failure);
        verify(redis).execute(any(RedisScript.class), anyList(), eq("1"), eq(request), eq("1"));
        verify(redis).execute(any(RedisScript.class), anyList(), eq("1"), eq(request));
        verifyNoMoreInteractions(redis);
    }

    @Test
    void invalidIdentifiersAreRejectedBeforeRedisAccess() {
        assertThatThrownBy(() -> stock.confirm(null, 1L, request, 1L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> stock.confirm(1L, null, request, 1L)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> stock.confirm(1L, 1L, request, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> stock.release(1L, 1L, null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(redis);
    }
}
