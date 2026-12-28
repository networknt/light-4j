package com.networknt.db;

import com.networknt.service.SingletonServiceFactory;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.util.DefaultLocale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

public class DataSourceSettingTest {

    @Test
    @DefaultLocale("tr-TR")
    public void testIdleTimeoutInTurkishLocale() {
        try (HikariDataSource ds = new CustomMysqlDataSource("CustomMysqlDataSource").getDataSource()) {
            assertEquals(50_000L, ds.getIdleTimeout());
        }
    }

    @Test
    public void testCustomMysqlDataSource() {
        CustomMysqlDataSource customMysqlDataSource = SingletonServiceFactory.getBean(CustomMysqlDataSource.class);
        HikariDataSource ds = customMysqlDataSource.getDataSource();
        assertEquals(ds.getIdleTimeout(), 50000);
        assertEquals(ds.getMinimumIdle(), 1);
        assertNotNull(ds);

    }

    @Test
    public void testMysqlDataSource() {
        MysqlDataSource customMysqlDataSource = SingletonServiceFactory.getBean(MysqlDataSource.class);
        HikariDataSource ds = customMysqlDataSource.getDataSource();
        assertEquals(ds.getIdleTimeout(), 600000);
        assertEquals(ds.getMinimumIdle(), -1);
        assertNotNull(ds);

    }
}
