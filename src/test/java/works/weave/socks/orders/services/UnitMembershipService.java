package works.weave.socks.orders.services;

import org.junit.Before;
import org.junit.Test;
import org.springframework.dao.DuplicateKeyException;
import works.weave.socks.orders.entities.Membership;
import works.weave.socks.orders.repositories.MembershipRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.Matchers.any;
import static org.mockito.Mockito.*;

public class UnitMembershipService {
    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    private static final String CUSTOMER = "57a98d98e4b00679b4a830b2";

    private MembershipRepository repository;
    private MembershipService service;

    @Before
    public void setUp() {
        repository = mock(MembershipRepository.class);
        when(repository.save(any(Membership.class))).thenAnswer(returnsFirstArg());
        service = new MembershipService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private Membership existing(boolean active, Date joinedAt) {
        Membership membership = new Membership(CUSTOMER);
        membership.setActive(active);
        membership.setJoinedAt(joinedAt);
        when(repository.findFirstByCustomerIdOrderByIdAsc(CUSTOMER)).thenReturn(membership);
        return membership;
    }

    @Test
    public void customerWhoNeverJoinedIsNotPremium() {
        assertFalse(service.isPremium(CUSTOMER));
    }

    @Test
    public void blankOrNullCustomerIsNeverPremiumAndNotLookedUp() {
        assertFalse(service.isPremium(null));
        assertFalse(service.isPremium("  "));
        verify(repository, never()).findFirstByCustomerIdOrderByIdAsc(any(String.class));
    }

    @Test
    public void joiningCreatesAnActiveMembershipDatedNow() {
        Membership membership = service.join(CUSTOMER);

        assertTrue(membership.isActive());
        assertEquals(CUSTOMER, membership.getCustomerId());
        assertEquals(Date.from(NOW), membership.getJoinedAt());
        assertNull(membership.getCancelledAt());
        verify(repository).save(membership);
    }

    @Test
    public void activeMemberIsPremium() {
        existing(true, Date.from(NOW));
        assertTrue(service.isPremium(CUSTOMER));
    }

    @Test
    public void joiningTwiceKeepsTheOriginalJoinDateAndDoesNotSave() {
        Date originally = Date.from(NOW.minusSeconds(86400));
        existing(true, originally);

        Membership membership = service.join(CUSTOMER);

        assertTrue(membership.isActive());
        assertEquals(originally, membership.getJoinedAt());
        verify(repository, never()).save(any(Membership.class));
    }

    @Test
    public void cancellingEndsTheMembership() {
        existing(true, Date.from(NOW.minusSeconds(86400)));

        Membership membership = service.cancel(CUSTOMER);

        assertFalse(membership.isActive());
        assertEquals(Date.from(NOW), membership.getCancelledAt());
        assertFalse(service.isPremium(CUSTOMER));
    }

    @Test
    public void cancellingANonMemberChangesNothing() {
        assertNull(service.cancel(CUSTOMER));
        verify(repository, never()).save(any(Membership.class));
    }

    @Test
    public void cancellingTwiceChangesNothing() {
        Membership membership = existing(false, Date.from(NOW.minusSeconds(86400)));
        membership.setCancelledAt(Date.from(NOW.minusSeconds(3600)));

        service.cancel(CUSTOMER);

        assertEquals(Date.from(NOW.minusSeconds(3600)), membership.getCancelledAt());
        verify(repository, never()).save(any(Membership.class));
    }

    @Test
    public void rejoiningAfterCancellingStartsANewPeriod() {
        Membership membership = existing(false, Date.from(NOW.minusSeconds(86400)));
        membership.setCancelledAt(Date.from(NOW.minusSeconds(3600)));

        service.join(CUSTOMER);

        assertTrue(membership.isActive());
        assertEquals(Date.from(NOW), membership.getJoinedAt());
        assertNull(membership.getCancelledAt());
    }

    @Test
    public void concurrentJoinFallsBackToTheRecordThatWon() {
        Membership winner = new Membership(CUSTOMER);
        winner.setActive(true);
        when(repository.findFirstByCustomerIdOrderByIdAsc(CUSTOMER)).thenReturn(null, winner);
        when(repository.save(any(Membership.class))).thenThrow(new DuplicateKeyException("dup"));

        assertSame(winner, service.join(CUSTOMER));
    }

    @Test
    public void concurrentJoinReactivatesAWinnerThatWasCancelled() {
        Membership winner = new Membership(CUSTOMER);
        winner.setActive(false);
        when(repository.findFirstByCustomerIdOrderByIdAsc(CUSTOMER)).thenReturn(null, winner);
        when(repository.save(any(Membership.class)))
                .thenThrow(new DuplicateKeyException("dup"))
                .thenAnswer(returnsFirstArg());

        Membership result = service.join(CUSTOMER);

        assertSame(winner, result);
        assertTrue(result.isActive());
        assertEquals(Date.from(NOW), result.getJoinedAt());
    }

    @Test
    public void duplicateKeyWithNoRecordToFallBackOnIsRethrownNotRetriedForever() {
        when(repository.findFirstByCustomerIdOrderByIdAsc(CUSTOMER)).thenReturn(null);
        when(repository.save(any(Membership.class))).thenThrow(new DuplicateKeyException("dup"));

        try {
            service.join(CUSTOMER);
            fail("Expected DuplicateKeyException");
        } catch (DuplicateKeyException expected) {
            // ok: one retry lookup, then give up
        }
        verify(repository, times(1)).save(any(Membership.class));
        verify(repository, times(2)).findFirstByCustomerIdOrderByIdAsc(CUSTOMER);
    }

    @Test(expected = IllegalArgumentException.class)
    public void joiningRequiresACustomerId() {
        service.join(" ");
    }

    @Test(expected = IllegalArgumentException.class)
    public void cancellingRequiresACustomerId() {
        service.cancel(null);
    }
}
