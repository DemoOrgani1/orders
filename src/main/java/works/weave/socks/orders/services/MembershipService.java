package works.weave.socks.orders.services;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import works.weave.socks.orders.entities.Membership;
import works.weave.socks.orders.repositories.MembershipRepository;

import java.time.Clock;
import java.util.Date;

/**
 * Premium membership: free to join, lasts until cancelled. Join and cancel are idempotent.
 */
@Service
public class MembershipService {
    private final MembershipRepository membershipRepository;
    private final Clock clock;

    @Autowired
    public MembershipService(MembershipRepository membershipRepository) {
        this(membershipRepository, Clock.systemUTC());
    }

    public MembershipService(MembershipRepository membershipRepository, Clock clock) {
        this.membershipRepository = membershipRepository;
        this.clock = clock;
    }

    public boolean isPremium(String customerId) {
        if (isBlank(customerId)) {
            return false;
        }
        Membership membership = membershipRepository.findFirstByCustomerIdOrderByIdAsc(customerId);
        return membership != null && membership.isActive();
    }

    /** The customer's membership record, or null if they never joined. */
    public Membership find(String customerId) {
        return isBlank(customerId) ? null : membershipRepository.findFirstByCustomerIdOrderByIdAsc(customerId);
    }

    /**
     * Makes the customer a member. Joining while already a member changes nothing (keeps joinedAt);
     * re-joining after cancelling starts a new membership period.
     */
    public Membership join(String customerId) {
        requireCustomerId(customerId);
        Membership membership = membershipRepository.findFirstByCustomerIdOrderByIdAsc(customerId);
        if (membership != null && membership.isActive()) {
            return membership;
        }
        if (membership == null) {
            membership = new Membership(customerId);
        }
        membership.setActive(true);
        membership.setJoinedAt(now());
        membership.setCancelledAt(null);
        try {
            return membershipRepository.save(membership);
        } catch (DuplicateKeyException e) {
            // A concurrent join created the record first (unique index on customerId): use theirs, once.
            Membership winner = membershipRepository.findFirstByCustomerIdOrderByIdAsc(customerId);
            if (winner == null) {
                throw e;
            }
            if (!winner.isActive()) {
                winner.setActive(true);
                winner.setJoinedAt(now());
                winner.setCancelledAt(null);
                return membershipRepository.save(winner);
            }
            return winner;
        }
    }

    /** Ends the membership. Cancelling when not a member changes nothing. Returns the record, or null. */
    public Membership cancel(String customerId) {
        requireCustomerId(customerId);
        Membership membership = membershipRepository.findFirstByCustomerIdOrderByIdAsc(customerId);
        if (membership == null || !membership.isActive()) {
            return membership;
        }
        membership.setActive(false);
        membership.setCancelledAt(now());
        return membershipRepository.save(membership);
    }

    private Date now() {
        return Date.from(clock.instant());
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static void requireCustomerId(String customerId) {
        if (isBlank(customerId)) {
            throw new IllegalArgumentException("A customer id is required.");
        }
    }
}
