package com.opsclear.service;

import com.opsclear.config.TrialProperties;
import com.opsclear.dto.CreateOrganisationRequest;
import com.opsclear.dto.UpdateOrganisationRequest;
import com.opsclear.exception.ConflictException;
import com.opsclear.exception.ErrorMessages;
import com.opsclear.exception.ForbiddenException;
import com.opsclear.exception.NotFoundException;
import com.opsclear.model.EmailSignupModel;
import com.opsclear.model.OrganisationModel;
import com.opsclear.model.OrganisationRole;
import com.opsclear.model.SignupCode;
import com.opsclear.model.TrialDays;
import com.opsclear.model.UserModel;
import com.opsclear.repository.EmailSignupRepository;
import com.opsclear.repository.OrganisationRepository;
import com.opsclear.repository.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
@Slf4j
public class OrganisationService {

    private final OrganisationRepository organisationRepository;
    private final UserRepository userRepository;
    private final FriendlyIdService friendlyIdService;
    private final TrialProperties trialProperties;
    private final EmailSignupRepository emailSignupRepository;
    private final boolean signupOpen;

    public OrganisationService(OrganisationRepository organisationRepository,
                               UserRepository userRepository,
                               FriendlyIdService friendlyIdService,
                               TrialProperties trialProperties,
                               EmailSignupRepository emailSignupRepository,
                               @Value("${opsclear.signup.open:true}") boolean signupOpen) {
        this.organisationRepository = organisationRepository;
        this.userRepository = userRepository;
        this.friendlyIdService = friendlyIdService;
        this.trialProperties = trialProperties;
        this.emailSignupRepository = emailSignupRepository;
        this.signupOpen = signupOpen;
    }

    /** Whether new organisations can be created (ADR-0066). Super users can always create one. */
    public boolean isSignupOpen() {
        return signupOpen;
    }

    @Transactional
    public OrganisationModel create(CreateOrganisationRequest request, UUID callerId) {
        UserModel caller = requireUser(callerId);
        requireSignupOpenOrSuperUser(caller);
        requireNoExistingOrganisation(callerId);
        requireSlugAvailable(request.getSlug());

        OrganisationModel org = OrganisationModel.builder()
                .name(request.getName())
                .slug(request.getSlug().toUpperCase())
                .createdBy(callerId)
                .trialEndsAt(newTrialEndsAt())
                .build();

        // JOB-238: requireSlugAvailable() above is a check-then-act race — two concurrent
        // requests for the same never-used slug can both pass it before either commits.
        // The partial unique index (V039) is the real guard; this turns its violation into
        // the same clean 409 instead of an uncaught DataIntegrityViolationException 500.
        try {
            org = organisationRepository.save(org);
        } catch (DataIntegrityViolationException e) {
            throw new ConflictException(ErrorMessages.Organisation.SLUG_ALREADY_EXISTS);
        }
        organisationRepository.saveMember(org.getId(), callerId, OrganisationRole.OWNER);
        friendlyIdService.seedForOrg(org.getId());

        log.info("Created organisation '{}' (slug={}) by user {}", org.getName(), org.getSlug(), callerId);
        redeemSignupCode(org, caller);
        return org;
    }

    @Transactional(readOnly = true)
    public OrganisationModel getById(UUID orgId, UUID callerId) {
        OrganisationModel org = requireOrg(orgId);
        requireMember(orgId, callerId);
        return org;
    }

    @Transactional(readOnly = true)
    public java.util.Optional<OrganisationModel> getMyOrganisation(UUID callerId) {
        return organisationRepository.findByMember(callerId);
    }

    @Transactional
    public OrganisationModel update(UUID orgId, UpdateOrganisationRequest request, UUID callerId) {
        OrganisationModel org = requireOrg(orgId);
        requireOwner(orgId, callerId);
        requireSlugAvailableForUpdate(request.getSlug(), orgId);

        org.setName(request.getName());
        org.setSlug(request.getSlug().toUpperCase());

        log.info("Updated organisation '{}' by user {}", orgId, callerId);
        try {
            return organisationRepository.save(org);
        } catch (DataIntegrityViolationException e) {
            throw new ConflictException(ErrorMessages.Organisation.SLUG_ALREADY_EXISTS);
        }
    }

    @Transactional
    public void softDelete(UUID orgId, UUID callerId) {
        OrganisationModel org = requireOrg(orgId);
        requireOwner(orgId, callerId);
        org.softDelete();
        organisationRepository.save(org);
        log.info("Soft-deleted organisation '{}' by user {}", orgId, callerId);
    }

    /**
     * ADR-0067: every new org starts a trial of {@code opsclear.trial.days}. A redeemed sign-up code overrides it
     * right after creation, in the same transaction ({@link #redeemSignupCode}).
     */
    private Instant newTrialEndsAt() {
        return Instant.now().plus(Duration.ofDays(trialProperties.days()));
    }

    /**
     * ADR-0066: the creator's oldest unredeemed sign-up with a code (their verified email, any case, any list) gives
     * the new org its benefit, once. Runs in the caller's transaction, so a failure here rolls back the org too.
     */
    private void redeemSignupCode(OrganisationModel org, UserModel caller) {
        emailSignupRepository.findOldestUnredeemedWithCode(caller.getEmail())
                .ifPresent(signup -> redeem(org, signup));
    }

    private void redeem(OrganisationModel org, EmailSignupModel signup) {
        Optional<SignupCode> parsed = SignupCode.parse(signup.getCode());
        if (parsed.isEmpty()) {
            // A code removed from the map after it was stored: nothing to give, the default trial stays
            log.warn("Sign-up {} has unknown code {}, nothing redeemed for organisation {}",
                    signup.getId(), signup.getCode(), org.getId());
            return;
        }
        SignupCode code = parsed.get();
        switch (code.benefit()) {
            case TrialDays(int totalDays) -> {
                Instant trialEndsAt = org.getCreatedAt().plus(Duration.ofDays(totalDays));
                organisationRepository.updateTrialEndsAt(org.getId(), trialEndsAt);
                org.setTrialEndsAt(trialEndsAt);
            }
        }
        emailSignupRepository.markRedeemed(signup.getId(), org.getId());
        log.info("Redeemed sign-up code {} (sign-up {}) for organisation {}", code, signup.getId(), org.getId());
    }

    // --- Guards ---

    private OrganisationModel requireOrg(UUID orgId) {
        return organisationRepository.findByIdAndDeletedAtIsNull(orgId)
                .orElseThrow(() -> new NotFoundException(ErrorMessages.Organisation.NOT_FOUND));
    }

    private UserModel requireUser(UUID userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new NotFoundException(ErrorMessages.User.NOT_FOUND));
    }

    private void requireSignupOpenOrSuperUser(UserModel caller) {
        // ADR-0066: closed until launch for everyone except super users (test orgs on prod). Invite accept
        // joins an existing org and never comes through here.
        if (!signupOpen && !caller.isSuperUser()) {
            throw new ForbiddenException(ErrorMessages.Organisation.SIGNUP_CLOSED);
        }
    }

    private void requireMember(UUID orgId, UUID userId) {
        organisationRepository.findMemberRole(orgId, userId)
                .orElseThrow(() -> new ForbiddenException(ErrorMessages.Organisation.NOT_A_MEMBER));
    }

    private void requireOwner(UUID orgId, UUID userId) {
        OrganisationRole role = organisationRepository.findMemberRole(orgId, userId)
                .orElseThrow(() -> new ForbiddenException(ErrorMessages.Organisation.NOT_A_MEMBER));
        if (role != OrganisationRole.OWNER) {
            throw new ForbiddenException(ErrorMessages.Organisation.INSUFFICIENT_PERMISSIONS_OWNER);
        }
    }

    private void requireNoExistingOrganisation(UUID callerId) {
        // JOB-241: the rest of the app (GET /organisations/mine, OrgContext,
        // OrgRequiredRoute) assumes exactly one org per user — without this guard a
        // second create() silently succeeded, leaving the caller a member of two and
        // /mine returning whichever one findByMember's unordered `.limit(1)` happened
        // to pick.
        if (organisationRepository.findByMember(callerId).isPresent()) {
            throw new ConflictException(ErrorMessages.Organisation.ALREADY_IN_ORGANISATION);
        }
    }

    private void requireSlugAvailable(String slug) {
        if (organisationRepository.existsBySlugAndDeletedAtIsNull(slug)) {
            throw new ConflictException(ErrorMessages.Organisation.SLUG_ALREADY_EXISTS);
        }
    }

    private void requireSlugAvailableForUpdate(String slug, UUID excludeId) {
        if (organisationRepository.existsBySlugAndIdNotAndDeletedAtIsNull(slug, excludeId)) {
            throw new ConflictException(ErrorMessages.Organisation.SLUG_ALREADY_EXISTS);
        }
    }
}
