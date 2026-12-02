package com.hmdp.task;

import com.hmdp.config.PaymentTimeoutProperties;
import com.hmdp.config.PaymentTimeoutProperties.Policy;
import com.hmdp.mq.PaymentTimeoutMessage;
import com.hmdp.task.PaymentTimeoutRepository.Check;
import com.hmdp.task.PaymentTimeoutRepository.Window;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaymentTimeoutServiceTest {
    private final PaymentTimeoutRepository repository = mock(PaymentTimeoutRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final PaymentTimeoutHandler handler = mock(PaymentTimeoutHandler.class);
    private final PaymentTimeoutProperties properties = new PaymentTimeoutProperties();
    private final PaymentTimeoutService service = new PaymentTimeoutService(properties,
            Collections.singletonMap("exampleHandler", handler), repository, events);
    private final PaymentTimeoutMessage message = new PaymentTimeoutMessage("example", 12, 2);

    private Policy configure() {
        Policy policy = new Policy();
        policy.setWaitTime(Duration.ofMinutes(2));
        policy.setCheckIntervals(Arrays.asList(Duration.ofSeconds(10), Duration.ofSeconds(20)));
        policy.setCancelHandler("exampleHandler");
        properties.getPolicies().put("example", policy);
        service.validatePolicies();
        return policy;
    }

    @Test
    void skipsMissedChecksAndAlwaysUsesOriginalDeadline() {
        Policy policy = configure();
        long end = service.deadline("example", 1000);
        assertEquals(121000, end);
        assertEquals(11000, policy.nextCheck(1000, end, 1000));
        assertEquals(31000, policy.nextCheck(1000, end, 18500));
        assertEquals(end, policy.nextCheck(1000, end, 31000));
        assertEquals(6000, policy.nextCheck(1000, 6000, 2000));
    }

    @Test
    void onlyAnUnpaidCurrentCheckSchedulesAnotherMessage() {
        configure();
        when(repository.lockCurrent(message)).thenReturn(new Window(1000, 121000, 19000));
        when(handler.isAwaitingPayment(12)).thenReturn(true);
        service.onCheck(message);
        Check next = new Check(new PaymentTimeoutMessage("example", 12, 3), 31000);
        verify(repository).advance(next);
        verify(events).publishEvent(next);
    }

    @Test
    void paidAndDuplicateChecksDoNotPublish() {
        configure();
        when(repository.lockCurrent(message)).thenReturn(new Window(1000, 121000, 20000), null);
        service.onCheck(message);
        service.onCheck(message);
        verify(handler, times(1)).isAwaitingPayment(12);
        verify(repository, times(1)).finish(message);
        verifyNoInteractions(events);
    }

    @Test
    void dueCheckRunsConfiguredHandlerAndPropagatesItsFailures() {
        configure();
        when(repository.lockCurrent(message)).thenReturn(new Window(1000, 121000, 121000));
        when(handler.cancelIfExpired(12)).thenThrow(new IllegalStateException("temporary")).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> service.onCheck(message));
        verify(repository, never()).finish(message);
        service.onCheck(message);
        verify(repository).finish(message);
        verifyNoInteractions(events);
    }

    @Test
    void exhaustedReplayDoesNotCancelAnOrderFromAnObsoleteRound() {
        configure();
        service.cancelAfterReplayFailure(message);
        verifyNoInteractions(handler);
        verify(repository, never()).finish(message);
    }

    @Test
    void exhaustedCurrentReplayUsesFailureHandlerEvenBeforePaymentDeadline() {
        configure();
        when(repository.lockCurrent(message)).thenReturn(new Window(1000, 121000, 11000));
        service.cancelAfterReplayFailure(message);
        verify(handler).cancelAfterReplayFailure(12);
        verify(repository).finish(message);
        verifyNoInteractions(events);
    }

    @Test
    void invalidHandlerOrIntervalIsRejectedAtStartup() {
        Policy policy = configure();
        policy.setCancelHandler("missingHandler");
        assertThrows(IllegalArgumentException.class, service::validatePolicies);
        policy.setCancelHandler("exampleHandler");
        policy.setCheckIntervals(Collections.singletonList(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, service::validatePolicies);
    }
}
