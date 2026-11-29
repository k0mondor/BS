package com.bs.approval.infrastructure.system;

import com.bs.approval.domain.system.DatabaseProbe;
import com.bs.approval.domain.system.DatabaseStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Profile("mysql")
public class JdbcDatabaseProbe implements DatabaseProbe {
    private static final Logger log = LoggerFactory.getLogger(JdbcDatabaseProbe.class);
    private final JdbcTemplate jdbcTemplate;

    public JdbcDatabaseProbe(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public DatabaseStatus check() {
        try {
            Integer result = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return Integer.valueOf(1).equals(result) ? DatabaseStatus.UP : DatabaseStatus.DOWN;
        } catch (DataAccessException exception) {
            // 不把连接异常细节和数据库地址返回客户端。
            log.warn("Database probe failed: {}", exception.getClass().getSimpleName());
            return DatabaseStatus.DOWN;
        }
    }
}
