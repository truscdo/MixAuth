package io.github.truscdo.mixauth.login;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoginHandoffServiceTest {

    @Test
    void publishesBeforeRecordingOnSuccess() {
        List<String> events = new ArrayList<>();
        AtomicBoolean rolledBack = new AtomicBoolean(false);

        boolean result = LoginHandoffService.publishThenRecord(
                () -> {
                    events.add("publish");
                    return true;
                },
                () -> rolledBack.set(true),
                () -> events.add("record"));

        assertTrue(result);
        assertFalse(rolledBack.get());
        assertEquals(List.of("publish", "record"), events);
    }

    @Test
    void skipsRecordingAndRollbackWhenPublishReturnsFalse() {
        AtomicBoolean recorded = new AtomicBoolean(false);
        AtomicBoolean rolledBack = new AtomicBoolean(false);

        boolean result = LoginHandoffService.publishThenRecord(
                () -> false,
                () -> rolledBack.set(true),
                () -> recorded.set(true));

        assertFalse(result);
        assertFalse(recorded.get());
        assertFalse(rolledBack.get());
    }

    @Test
    void rollsBackPublishWhenRecordingThrows() {
        List<String> events = new ArrayList<>();

        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                () -> LoginHandoffService.publishThenRecord(
                        () -> {
                            events.add("publish");
                            return true;
                        },
                        () -> events.add("rollback"),
                        () -> {
                            events.add("record");
                            throw new IllegalStateException("db write failed");
                        }));

        assertEquals("db write failed", thrown.getMessage());
        assertEquals(List.of("publish", "record", "rollback"), events);
    }
}
