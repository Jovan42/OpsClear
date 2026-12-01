package com.opsclear.exception;

public final class ErrorMessages {

    private ErrorMessages() {
    }

    public static final class Project {
        public static final String NOT_FOUND = "Project not found";
        public static final String NAME_ALREADY_EXISTS = "A project with this name already exists";
        public static final String COMPLETED_NO_MUTATIONS = "This project is completed and no longer accepts changes";
        public static final String HAS_OPEN_JOBS =
                "Cannot complete project: %d job(s) are still IN_PROGRESS or BLOCKED";
        public static final String COMPLETION_GATE_REQUIRES_APPROVALS_ADDON =
                "An active APPROVALS add-on (not past due) is required to require approval for job completion";
        public static final String UNKNOWN_JOB_SECTION =
                "hiddenJobSections contains an unknown section; allowed: NOTES, APPROVALS, RELATIONSHIPS, LINKS, "
                        + "STATUS_HISTORY";

        private Project() {
        }
    }

    public static final class User {
        public static final String NOT_FOUND = "User not found";
        public static final String SEARCH_QUERY_TOO_SHORT = "Search query must be at least 2 characters";

        private User() {
        }
    }

    public static final class UserPreferences {
        public static final String UI_REQUIRED = "ui is required and must be an object";
        public static final String INVALID_KEY =
                "Invalid preference key '%s': use 1-64 letters, digits or underscores";
        public static final String INVALID_VALUE =
                "Invalid value for preference '%s': must be a string, number, boolean or null";
        public static final String STRING_TOO_LONG = "Value for preference '%s' is longer than %d characters";
        public static final String TOO_MANY_KEYS = "Too many preferences: at most %d are allowed";
        public static final String TOO_LARGE = "Preferences are too large: at most %d bytes are allowed";

        private UserPreferences() {
        }
    }

    public static final class Member {
        public static final String NOT_FOUND = "Member not found";
        public static final String NOT_A_MEMBER = "You are not a member of this project";
        public static final String INSUFFICIENT_PERMISSIONS_OWNER_OR_ADMIN =
                "Insufficient permissions: OWNER or ADMIN role required";
        public static final String INSUFFICIENT_PERMISSIONS_OWNER =
                "Insufficient permissions: OWNER role required";
        public static final String CANNOT_ASSIGN_OWNER_ROLE = "Cannot assign OWNER role";
        public static final String ALREADY_A_MEMBER = "User is already a member of this project";
        public static final String CANNOT_CHANGE_OWNER_ROLE = "Cannot change the project owner's role";
        public static final String CANNOT_REMOVE_OWNER = "Cannot remove the project owner";
        private Member() {
        }
    }

    public static final class Job {
        public static final String NOT_FOUND = "Job not found";
        public static final String ASSIGNED_USER_NOT_FOUND = "Assigned user not found";
        public static final String ACCESS_DENIED_NOT_ASSIGNED =
                "Access denied: you are not assigned to this job";
        public static final String INVALID_TRANSITION = "Invalid transition: ";
        public static final String ONLY_OWNER_ADMIN_CAN_REOPEN =
                "Only OWNER or ADMIN can reopen a completed job";
        public static final String ONLY_OWNER_ADMIN_OR_ASSIGNEE_CAN_CHANGE_STATUS =
                "Only OWNER, ADMIN, or the assigned member can change job status";
        public static final String BLOCK_REASON_REQUIRED =
                "A block reason is required when blocking a job";
        private Job() {
        }
    }

    public static final class BlockReason {
        public static final String NOT_FOUND = "Block reason not found";

        private BlockReason() {
        }
    }

    public static final class Milestone {
        public static final String NOT_FOUND = "Milestone not found";

        private Milestone() {
        }
    }

    public static final class ApiKey {
        public static final String NOT_FOUND = "API key not found";
        public static final String RATE_LIMIT_EXCEEDED = "Rate limit exceeded. Try again in %d second(s).";

        private ApiKey() {
        }
    }

    public static final class JobRelationship {
        public static final String NOT_FOUND = "Job relationship not found";
        public static final String SELF_REFERENCE = "A job cannot have a relationship with itself";
        public static final String ALREADY_EXISTS = "This relationship already exists";

        private JobRelationship() {
        }
    }

    public static final class JobTemplate {
        public static final String NOT_FOUND = "Job template not found";
        public static final String ACTIVE_SCHEDULES = "Template is used by active schedules: ";
        public static final String ASSIGNEE_NOT_FOUND = "Assignee not found";
        public static final String DEFAULT_TYPE_ID_PROJECT_SCOPE_ONLY =
                "defaultTypeId can only be set on project-scoped templates";
        public static final String DEFAULT_TYPE_NAME_ORG_SCOPE_ONLY =
                "defaultTypeName can only be set on org-scoped templates";

        private JobTemplate() {
        }
    }

    public static final class RecurringSchedule {
        public static final String NOT_FOUND = "Recurring schedule not found";
        public static final String ASSIGNEE_NOT_FOUND = "Assignee not found";
        public static final String INVALID_CRON = "Invalid cron expression: ";
        public static final String CRON_INTERVAL_TOO_SHORT =
                "Cron expression must have a minimum interval of 1 hour";
        public static final String INVALID_TIMEZONE = "Invalid timezone: ";

        private RecurringSchedule() {
        }
    }

    public static final class ScheduleMissedRun {
        public static final String NOT_FOUND = "Missed run not found";

        private ScheduleMissedRun() {
        }
    }

    public static final class Organisation {
        public static final String NOT_FOUND = "Organisation not found";
        public static final String NOT_IN_ORG = "You must belong to an organisation to perform this action";
        public static final String ALREADY_IN_ORGANISATION = "You already belong to an organisation";
        public static final String SLUG_ALREADY_EXISTS = "An organisation with this slug already exists";
        public static final String INSUFFICIENT_PERMISSIONS_OWNER =
                "Insufficient permissions: OWNER role required";
        public static final String INSUFFICIENT_PERMISSIONS_OWNER_OR_ADMIN =
                "Insufficient permissions: OWNER or ADMIN role required";
        public static final String NOT_A_MEMBER = "You are not a member of this organisation";
        public static final String MEMBER_NOT_FOUND = "Member not found in this organisation";
        public static final String CANNOT_ASSIGN_OWNER_ROLE = "Cannot assign OWNER role";
        public static final String CANNOT_CHANGE_OWNER_ROLE = "Cannot change the organisation owner's role";
        public static final String CANNOT_REMOVE_OWNER = "Cannot remove the organisation owner";
        public static final String SIGNUP_CLOSED = "Sign-up is closed until launch";
        public static final String LOCKED = "Your organisation's trial has ended";

        private Organisation() {
        }
    }

    // ADR-0064: the support address, also in the frontend (utils/support.ts) and the legal pages
    public static final String SUPPORT_EMAIL = "support@opsclear.app";

    // ADR-0067: member and active project caps, for trial and paid orgs. The CONTACT_US variants are for trial and
    // locked orgs while lock-out is off, when nobody can pay yet (ADR-0068).
    public static final class PlanLimit {
        public static final String TRIAL_MEMBERS = "Your trial allows %d members. Subscribe to add more.";
        public static final String PLAN_MEMBERS = "Your plan allows %d members. Upgrade to add more.";
        public static final String TRIAL_PROJECTS =
                "Your trial allows %d active projects. Upgrade or complete a project.";
        public static final String PLAN_PROJECTS =
                "Your plan allows %d active projects. Upgrade or complete a project.";
        // Accepting an invite: the caller isn't a member yet, so the message points them at the owner
        public static final String ORG_FULL = "This organisation is full. Ask the owner to upgrade.";
        public static final String TRIAL_MEMBERS_CONTACT_US =
                "Your trial allows %d members. Contact us at " + SUPPORT_EMAIL + " to add more.";
        public static final String TRIAL_PROJECTS_CONTACT_US =
                "Your trial allows %d active projects. Complete a project, or contact us at " + SUPPORT_EMAIL
                        + " for more.";
        public static final String ORG_FULL_CONTACT_US = "This organisation is full. Ask the owner to contact us.";

        private PlanLimit() {
        }
    }

    public static final class OrgSettings {
        public static final String NOT_FOUND = "Organisation settings not found";
        public static final String INVALID_PREFIX = "Prefix must be 2–3 letters A–Z: \"%s\"";
        public static final String PREFIXES_NOT_DISTINCT = "Prefixes must be different from each other";
        public static final String PREFIX_USED_BY_OTHER_TYPE = "Prefix \"%s\" is already used by existing %s";

        private OrgSettings() {
        }
    }

    public static final class OrgInvite {
        public static final String NOT_FOUND = "Invite not found";
        public static final String ALREADY_PENDING = "A pending invite already exists for this email";
        public static final String EMAIL_ALREADY_MEMBER =
                "This email address is already a member of the organisation";
        public static final String INVALID = "This invite is no longer valid";
        public static final String EMAIL_MISMATCH =
                "This invite was sent to a different email address";
        public static final String RESEND_COOLDOWN =
                "This invite email was sent recently. Try again in a few minutes";

        private OrgInvite() {
        }
    }

    public static final class Approval {
        public static final String NOT_FOUND = "Approval not found";
        public static final String ALREADY_DECIDED = "This approval has already been decided";
        public static final String CANNOT_SET_PENDING = "Cannot transition an approval back to PENDING";
        public static final String ACCESS_DENIED_NOT_ASSIGNED =
                "Access denied: you are not assigned to this job";
        public static final String COMPLETION_ALREADY_PENDING =
                "A completion approval is already pending for this job";
        public static final String CANNOT_SET_CANCELLED =
                "Use the cancel endpoint to withdraw a completion approval";
        public static final String CANCEL_DENIED =
                "Only the requester or a project Owner/Admin can withdraw this approval";
        public static final String ONLY_COMPLETION_CANCELLABLE = "Only completion approvals can be withdrawn";
        private Approval() {
        }
    }

    public static final class Link {
        public static final String NOT_FOUND = "Link not found";
        public static final String INVALID_URL = "URL is invalid or uses a disallowed scheme";

        private Link() {
        }
    }

    public static final class SubscriptionTier {
        public static final String NOT_FOUND = "Subscription tier not found";

        private SubscriptionTier() {
        }
    }

    public static final class SubscriptionAddon {
        public static final String NOT_FOUND = "Subscription addon not found";

        private SubscriptionAddon() {
        }
    }

    public static final class Feedback {
        public static final String NOT_FOUND = "Feedback submission not found";
        public static final String ALREADY_REVIEWED = "This submission has already been reviewed";

        private Feedback() {
        }
    }

    public static final class EmailSignup {
        public static final String NOT_FOUND = "Sign-up not found";
        public static final String UNKNOWN_LIST = "Unknown sign-up list";
        public static final String UNKNOWN_CODE = "This code isn't valid";

        private EmailSignup() {
        }
    }

    public static final class JobType {
        public static final String NOT_FOUND = "Job type not found";
        public static final String STILL_REFERENCED_BY_JOBS =
                "Cannot delete type: %d job(s) still use this type";
        public static final String STILL_REFERENCED_BY_TEMPLATES =
                "Cannot delete type: %d template(s) still use this type";
        public static final String STILL_REFERENCED_BY_JOBS_AND_TEMPLATES =
                "Cannot delete type: %d job(s) and %d template(s) still use this type";

        private JobType() {
        }
    }

    public static final class Stats {
        public static final String INVALID_WEEKS = "weeks must be 4, 12 or 26";
        public static final String INVALID_TIMEZONE = "tz must be a valid IANA time zone ID, e.g. Europe/Belgrade";
        public static final String MEMBER_FILTER_NOT_ALLOWED = "Members can only view their own stats";

        private Stats() {
        }
    }

    public static final class Notification {
        public static final String NOT_FOUND = "Notification not found";
        public static final String INVALID_PAGE = "page must be 0 or greater";
        public static final String INVALID_SIZE = "size must be between 1 and %d";
        public static final String UNKNOWN_TYPE = "Unknown notification type: %s";
        public static final String CANNOT_MUTE_SUBSCRIPTION_PAST_DUE =
                "SUBSCRIPTION_PAST_DUE notifications can't be muted";

        private Notification() {
        }
    }

    public static final class Paddle {
        public static final String INTERNAL_ORG_NOT_BILLED =
                "Internal organisations are not billed and have no Paddle subscription";
        public static final String NO_SUBSCRIPTION_RECORD =
                "No subscription found for this organisation — select a tier first";
        public static final String CUSTOMER_ALREADY_EXISTS =
                "This organisation already has a Paddle customer";
        public static final String NO_PADDLE_SUBSCRIPTION_YET =
                "This organisation has not completed Paddle checkout yet — there is no "
                        + "subscription to update";
        public static final String PRICE_NOT_SYNCED_TO_PADDLE =
                "This tier/add-on has not been synced to Paddle yet — update its price via "
                        + "the super admin console, or run the catalog sync, before it can be "
                        + "selected on a Paddle subscription";
        public static final String PAID_PLAN_CHANGE_NEEDS_PADDLE =
                "This organisation is billed through a Paddle subscription — change the tier or add-ons "
                        + "through the Paddle subscription update, not by saving a new selection";
        public static final String INVALID_WEBHOOK_SIGNATURE = "Invalid Paddle webhook signature";
        public static final String SUBSCRIPTION_PAST_DUE =
                "This organisation's subscription payment is past due — this action is "
                        + "read-only until payment is resolved";
        public static final String CANCELLATION_ALREADY_SCHEDULED =
                "A cancellation is already scheduled for this subscription";
        public static final String NO_CANCELLATION_SCHEDULED =
                "There's no scheduled cancellation on this subscription to resume";
        public static final String NO_PENDING_DOWNGRADE_TO_CANCEL =
                "There's no pending downgrade on this subscription to cancel";
        public static final String MIXED_UPGRADE_DOWNGRADE_NOT_ALLOWED =
                "This change both adds something more expensive and removes something cheaper — "
                        + "please save these as two separate changes";
        public static final String CREDIT_SYNC_FAILED =
                "Failed to sync this credit to Paddle — the grant was not saved. Please retry.";
        public static final String CUSTOMER_SETUP_FAILED =
                "Couldn't set up billing with Paddle. Please try again in a few minutes.";
        public static final String CUSTOMER_EMAIL_BELONGS_TO_ANOTHER_ORG =
                "Your email is already the billing contact for another organisation's subscription, "
                        + "and Paddle allows one billing customer per email";

        private Paddle() {
        }
    }
}
