package ro.upt.exchange.s1.realtime;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.mock.env.MockEnvironment;
import ro.upt.exchange.s1.domain.Role;
import ro.upt.exchange.s1.events.BookSnapshot;
import ro.upt.exchange.s1.events.BotConfigChangedPayload;
import ro.upt.exchange.s1.events.OrderEventPayload;
import ro.upt.exchange.s1.events.PriceUpdatedPayload;
import ro.upt.exchange.s1.events.TradeExecutedPayload;
import ro.upt.exchange.s1.platform.JwtService;
import ro.upt.exchange.s1.platform.PlatformProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class RealtimeUnitTest {

    private static final PlatformProperties PROPS = new PlatformProperties(
            "test-secret-test-secret-test-secret-test-secret",
            new BigDecimal("10000.00"));

    @Test
    void stompAuthRejectsXUserIdOutsideLocalOrTestProfile() {
        JwtService jwt = new JwtService(PROPS);
        MockEnvironment demoEnv = new MockEnvironment().withProperty("spring.profiles.active", "demo");
        demoEnv.setActiveProfiles("demo");
        StompAuthChannelInterceptor interceptor = new StompAuthChannelInterceptor(jwt, demoEnv);

        StompHeaderAccessor spoof = StompHeaderAccessor.create(StompCommand.CONNECT);
        spoof.setLeaveMutable(true);
        spoof.addNativeHeader("X-User-Id", "2");
        Message<byte[]> msg = MessageBuilder.createMessage(new byte[0], spoof.getMessageHeaders());

        interceptor.preSend(msg, mock(MessageChannel.class));
        assertThat(spoof.getUser()).isNull();

        String token = jwt.issue(7L, 7L, "trader", Role.TRADER);
        StompHeaderAccessor valid = StompHeaderAccessor.create(StompCommand.CONNECT);
        valid.setLeaveMutable(true);
        valid.addNativeHeader("Authorization", "Bearer " + token);
        Message<byte[]> authMsg = MessageBuilder.createMessage(new byte[0], valid.getMessageHeaders());

        interceptor.preSend(authMsg, mock(MessageChannel.class));
        assertThat(valid.getUser()).isNotNull();
        assertThat(valid.getUser().getName()).isEqualTo("7");
    }

    @Test
    void stompLivePublisherRoutesAllFiveDestinations() {
        SimpMessagingTemplate template = mock(SimpMessagingTemplate.class);
        StompLivePublisher publisher = new StompLivePublisher(template);

        PriceUpdatedPayload price = new PriceUpdatedPayload("ACME", new BigDecimal("101.00"), new BigDecimal("100.00"));
        BookSnapshot book = new BookSnapshot("ACME", new BigDecimal("101.00"), null, null, List.of(), List.of(), Instant.now());
        TradeExecutedPayload trade = new TradeExecutedPayload(1L, "ACME", 2L, 3L, 4L, 5L, 10, new BigDecimal("101.00"), new BigDecimal("1010.00"), Instant.now());
        OrderEventPayload order = new OrderEventPayload(2L, 4L, "ACME", "BUY", "LIMIT", new BigDecimal("101.00"), 10, 0, "FILLED", null, "WEB", 1L, Instant.now());
        BotConfigChangedPayload cfg = new BotConfigChangedPayload(1L, 9L, "ACME", true, 50, 20, 3000, new BigDecimal("0.500"), 2000, "admin", Instant.now());

        publisher.priceChanged(price);
        publisher.bookChanged(book);
        publisher.tradeExecuted(trade);
        publisher.orderUpdated(4L, order);
        publisher.botConfigChanged(cfg);

        verify(template).convertAndSend("/topic/prices/ACME", price);
        verify(template).convertAndSend("/topic/book/ACME", book);
        verify(template).convertAndSend("/topic/trades/ACME", trade);
        verify(template).convertAndSendToUser("4", "/queue/orders", order);
        verify(template).convertAndSendToUser("9", "/queue/bot-config", cfg);
        verify(template).convertAndSend("/topic/bot-config/ACME", cfg);
    }
}
