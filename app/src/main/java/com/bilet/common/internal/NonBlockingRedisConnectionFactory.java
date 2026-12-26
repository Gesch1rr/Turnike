package com.bilet.common.internal;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisSentinelConnection;

record NonBlockingRedisConnectionFactory(RedisConnectionFactory delegate, RedisConnector connector)
        implements RedisConnectionFactory {

    @Override
    public RedisConnection getConnection() {
        return connectedDelegate().getConnection();
    }

    @Override
    public RedisClusterConnection getClusterConnection() {
        return connectedDelegate().getClusterConnection();
    }

    @Override
    public RedisSentinelConnection getSentinelConnection() {
        return connectedDelegate().getSentinelConnection();
    }

    @Override
    public boolean getConvertPipelineAndTxResults() {
        return delegate.getConvertPipelineAndTxResults();
    }

    @Override
    public DataAccessException translateExceptionIfPossible(RuntimeException ex) {
        return delegate.translateExceptionIfPossible(ex);
    }

    private RedisConnectionFactory connectedDelegate() {
        if (!connector.isConnected()) {
            throw new RedisConnectionFailureException("Redis connection is not established yet");
        }
        return delegate;
    }
}
