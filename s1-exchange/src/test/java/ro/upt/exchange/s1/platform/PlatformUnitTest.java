package ro.upt.exchange.s1.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import ro.upt.exchange.s1.config.ExchangeTopics;
import ro.upt.exchange.s1.domain.*;
import ro.upt.exchange.s1.ops.IncidentService;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PlatformUnitTest {

    private static final PlatformProperties PROPS = new PlatformProperties(
            "test-secret-test-secret-test-secret-test-secret",
            new BigDecimal("10000.00"));

    private static final ExchangeTopics TOPICS = new ExchangeTopics(
            3, (short) 1,
            "exchange.order-commands", "exchange.orders", "exchange.trades",
            "exchange.prices", "exchange.incidents", "exchange.bots");

    @Test
    void jwtServiceIssuesAndParsesClaims() {
        JwtService jwt = new JwtService(PROPS);
        String token = jwt.issue(42L, 99L, "alice", Role.TRADER);
        Claims claims = jwt.parse(token);

        assertThat(claims.getSubject()).isEqualTo("42");
        assertThat(claims.get("accountId", Number.class).longValue()).isEqualTo(99L);
        assertThat(claims.get("username", String.class)).isEqualTo("alice");
        assertThat(claims.get("role", String.class)).isEqualTo("TRADER");
    }

    @Test
    void authServiceRegistersWith10000EurAndRejectsDuplicates() {
        UserRepository users = mock(UserRepository.class);
        AccountRepository accounts = mock(AccountRepository.class);
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        JwtService jwt = new JwtService(PROPS);
        AuthService auth = new AuthService(users, accounts, encoder, PROPS, jwt);

        when(users.existsByUsername("alice")).thenReturn(false);
        when(users.existsByEmail("alice@example.com")).thenReturn(false);
        when(users.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(7L);
            return u;
        });
        when(accounts.save(any(Account.class))).thenAnswer(inv -> {
            Account a = inv.getArgument(0);
            a.setId(11L);
            return a;
        });

        AuthService.AuthResponse resp = auth.register("alice", "alice@example.com", "secret123");
        assertThat(resp.accountId()).isEqualTo(11L);
        assertThat(resp.user().username()).isEqualTo("alice");
        assertThat(resp.user().role()).isEqualTo("TRADER");
        verify(accounts).save(argThat(a -> a.getCashBalance().compareTo(new BigDecimal("10000.00")) == 0));

        when(users.existsByUsername("alice")).thenReturn(true);
        assertThatThrownBy(() -> auth.register("alice", "alice@example.com", "secret123"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
    }

    @Test
    void accountLedgerRejectsNegativeAndInsufficientAmounts() {
        AccountRepository accounts = mock(AccountRepository.class);
        PortfolioRepository portfolios = mock(PortfolioRepository.class);
        OrderRepository orders = mock(OrderRepository.class);
        AccountLedgerImpl ledger = new AccountLedgerImpl(accounts, portfolios, orders);

        assertThatThrownBy(() -> ledger.reserveCash(1L, new BigDecimal("-1.00")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ledger.reserveShares(1L, 2L, -5))
                .isInstanceOf(IllegalArgumentException.class);

        when(accounts.reserveCash(1L, new BigDecimal("500.00"))).thenReturn(0);
        assertThatThrownBy(() -> ledger.reserveCash(1L, new BigDecimal("500.00")))
                .isInstanceOf(InsufficientFundsException.class);

        when(portfolios.reserveShares(1L, 2L, 10)).thenReturn(0);
        assertThatThrownBy(() -> ledger.reserveShares(1L, 2L, 10))
                .isInstanceOf(InsufficientSharesException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void outboxRelayMarksPublishedAndRaisesIncidentOnFirstFailure() {
        OutboxEventRepository outbox = mock(OutboxEventRepository.class);
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        IncidentService incidents = mock(IncidentService.class);
        OutboxRelay relay = new OutboxRelay(outbox, kafka, new ObjectMapper(), incidents, TOPICS);

        OutboxEvent okEvent = new OutboxEvent(UUID.randomUUID(), "exchange.trades", "ACME", "TradeExecuted", Map.of("x", 1));
        OutboxEvent failEvent = new OutboxEvent(UUID.randomUUID(), "exchange.orders", "ACME", "OrderPlaced", Map.of("x", 2));
        when(outbox.lockUnpublishedBatch(100)).thenReturn(List.of(okEvent, failEvent));
        when(kafka.send(eq("exchange.trades"), eq("ACME"), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(kafka.send(eq("exchange.orders"), eq("ACME"), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));

        relay.publishBatch();

        verify(outbox).markPublished(eq(okEvent.getId()), any());
        verify(outbox).markAttempt(failEvent.getId());
        verify(incidents).raise(eq(IncidentType.EVENT_PUBLISH_FAILED), eq(IncidentSeverity.HIGH),
                isNull(), isNull(), isNull(), contains("OrderPlaced"), anyMap());
    }
}
