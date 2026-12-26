package com.networknt.utility;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConfigUtilsTest {
    @Test
    void firstMatchingSegmentWinsAndReturnsOriginalKey() {
        var rules = new LinkedHashMap<String, Object>();
        rules.put("/v1@POST", true);
        rules.put("/v1/pets@post", true);
        assertEquals("/v1@POST", ConfigUtils.findServiceEntry("post", "/v1/pets", rules));
        assertEquals("/v1/pets@post", ConfigUtils.findServiceEntry("PoSt", "/v1/pets/1", rules.reversed()));
        assertNull(ConfigUtils.findServiceEntry("get", "/v1/pets", rules));
        assertNull(ConfigUtils.findServiceEntry("post", "/v10/pets", rules));
        assertNull(ConfigUtils.findServiceEntry("post", "/V1/pets", rules));
    }

    @Test
    void logsMissingMethodsAndContinuesToValidRule() {
        var rules = new LinkedHashMap<String, Object>();
        rules.put("/broken", true);
        rules.put("/empty@", true);
        rules.put("/pets@POST", true);
        Logger logger = (Logger) LoggerFactory.getLogger(ConfigUtils.class);
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            assertEquals("/pets@POST", ConfigUtils.findServiceEntry("post", "/pets", rules));
            ConfigUtils.findServiceEntry("post", "/pets", rules);
            assertEquals(2, events.list.stream().filter(event -> event.getLevel() == Level.ERROR).count());
            for (String key : new String[]{"/broken", "/empty@"}) {
                assertTrue(events.list.stream().anyMatch(event -> event.getLevel() == Level.ERROR
                        && event.getFormattedMessage().contains(key)));
            }
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }
}
