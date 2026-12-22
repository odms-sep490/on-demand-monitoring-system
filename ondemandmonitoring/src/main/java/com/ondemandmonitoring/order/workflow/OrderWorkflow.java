package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.enums.OrderStatus;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.ondemandmonitoring.order.workflow.OrderWorkflow.Stage.*;
import static com.ondemandmonitoring.role.enumeration.RoleCode.*;

/** Pre-quotation routing only. Domain services verify evidence before committing a transition. */
public final class OrderWorkflow {
    private OrderWorkflow() {}

    public enum Stage {
        SUBMITTED, INITIAL_REVIEW, FEASIBILITY_REVIEW, SURVEY, SCOPE_PREPARATION,
        WAITING_CUSTOMER_RESPONSE, SCOPE_CONFIRMATION, READY_FOR_QUOTATION, FINISHED
    }

    public enum Block { ACCESS_DENIED, WAITING_MANAGER, WAITING_CUSTOMER, READY, FINISHED, MODULE_DISABLED }
    public enum Request { INFORMATION, PROPOSAL }

    public enum Action {
        CLAIM(MANAGER, SUBMITTED),
        ASSIGN(ADMIN, SUBMITTED),
        COMPLETE_INITIAL(MANAGER, INITIAL_REVIEW),
        REQUIRE_SURVEY(MANAGER, FEASIBILITY_REVIEW),
        WAIVE_SURVEY(MANAGER, FEASIBILITY_REVIEW),
        REUSE_SURVEY(MANAGER, FEASIBILITY_REVIEW),
        COMPLETE_SURVEY(MANAGER, SURVEY),
        SEND_PROPOSAL(MANAGER, SCOPE_PREPARATION),
        WITHDRAW_PROPOSAL(MANAGER, WAITING_CUSTOMER_RESPONSE),
        INHERIT_CONFIRMATION(MANAGER, SCOPE_PREPARATION),
        REQUEST_INFO(MANAGER, INITIAL_REVIEW, FEASIBILITY_REVIEW, SURVEY, SCOPE_PREPARATION),
        RESPOND(CUSTOMER, WAITING_CUSTOMER_RESPONSE),
        WITHDRAW_INFO(MANAGER, WAITING_CUSTOMER_RESPONSE),
        ACCEPT_PROPOSAL(CUSTOMER, WAITING_CUSTOMER_RESPONSE),
        VERIFY_CONFIRMATION(ADMIN, WAITING_CUSTOMER_RESPONSE),
        REQUEST_CHANGES(CUSTOMER, WAITING_CUSTOMER_RESPONSE),
        COMPLETE_REVIEW(MANAGER, SCOPE_CONFIRMATION),
        REASSESS(MANAGER, SCOPE_CONFIRMATION, READY_FOR_QUOTATION),
        REJECT(MANAGER, INITIAL_REVIEW, FEASIBILITY_REVIEW, SURVEY, SCOPE_PREPARATION, SCOPE_CONFIRMATION),
        CANCEL(CUSTOMER, SUBMITTED, INITIAL_REVIEW, FEASIBILITY_REVIEW, SURVEY, SCOPE_PREPARATION,
                WAITING_CUSTOMER_RESPONSE, SCOPE_CONFIRMATION, READY_FOR_QUOTATION);

        final RoleCode role;
        final Set<Stage> from;

        Action(RoleCode role, Stage... stages) {
            this.role = role;
            this.from = Set.of(stages);
        }
    }

    public record State(String orderId, String customer, String manager, OrderStatus status, Stage stage,
                        long orderVersion, long workflowVersion, Stage resume, Request request,
                        UUID requestId, Instant dueAt) {}
    public record Actor(String id, RoleCode role) {}
    public record Command(String orderId, long orderVersion, long workflowVersion, Action action,
                          UUID requestId, String assignee, Stage reassessAt, String reason) {}
    public record View(Stage stage, OrderStatus status, RoleCode responsibleRole, Instant dueAt,
                       long orderVersion, long workflowVersion, Action primaryAction,
                       List<Action> availableActions, Block blockedReason) {}

    private static boolean participant(State s, Actor a) {
        if (a == null || a.id() == null || a.id().isBlank() || a.role() == null) return false;
        return switch (a.role()) {
            case CUSTOMER -> a.id().equals(s.customer());
            case MANAGER -> s.stage() == SUBMITTED || a.id().equals(s.manager());
            case ADMIN -> true;
            default -> false;
        };
    }

    private static boolean allowed(State s, Actor a, Action action) {
        if (action.role != a.role() || !action.from.contains(s.stage())) return false;
        return switch (action) {
            case RESPOND, WITHDRAW_INFO -> s.request() == Request.INFORMATION;
            case ACCEPT_PROPOSAL, VERIFY_CONFIRMATION, REQUEST_CHANGES, WITHDRAW_PROPOSAL -> s.request() == Request.PROPOSAL;
            default -> true;
        };
    }

    public static View view(State s, Actor a) {
        if (!participant(s, a)) throw new ApiException(ErrorCode.ACCESS_DENIED);
        RoleCode owner = switch (s.stage()) {
            case FINISHED -> null;
            case WAITING_CUSTOMER_RESPONSE -> CUSTOMER;
            default -> MANAGER;
        };
        var actions = java.util.Arrays.stream(Action.values()).filter(x -> x!=Action.VERIFY_CONFIRMATION && allowed(s, a, x)).toList();
        // Cancellation, rejection and invalidation are never the default CTA.
        var primary = actions.stream().filter(x -> x != Action.CANCEL && x != Action.REJECT
                && x != Action.REASSESS).findFirst().orElse(null);
        Block block = null;
        if (primary == null) {
            if (s.stage() == FINISHED) block = Block.FINISHED;
            else if (s.stage() == READY_FOR_QUOTATION) block = Block.READY;
            else if (a.role() == ADMIN) block = Block.ACCESS_DENIED;
            else block = owner == CUSTOMER ? Block.WAITING_CUSTOMER : Block.WAITING_MANAGER;
        }
        return new View(s.stage(), s.status(), owner, s.dueAt(), s.orderVersion(), s.workflowVersion(),
                primary, actions, block);
    }

    public static State next(State s, Actor actor, Command c, Instant dueAt) {
        if (c == null || !s.orderId().equals(c.orderId()) || !participant(s, actor))
            throw new ApiException(ErrorCode.ACCESS_DENIED);
        Action action = c.action();
        require(action != null);
        if (actor.role() != action.role) throw new ApiException(ErrorCode.ACCESS_DENIED);
        if (s.orderVersion() != c.orderVersion() || s.workflowVersion() != c.workflowVersion())
            throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        require(allowed(s, actor, action));
        boolean opening = action == Action.REQUEST_INFO || action == Action.SEND_PROPOSAL;
        if (s.stage() == WAITING_CUSTOMER_RESPONSE) {
            if (s.requestId() == null || !s.requestId().equals(c.requestId()))
                throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
        } else require(opening == (c.requestId() != null));
        require((action == Action.ASSIGN) == (c.assignee() != null));
        if (c.assignee() != null) require(!c.assignee().isBlank());
        require((action == Action.REASSESS) == (c.reassessAt() != null));
        if (action == Action.REASSESS)
            require(Set.of(FEASIBILITY_REVIEW, SURVEY, SCOPE_PREPARATION).contains(c.reassessAt()));
        if (action == Action.REJECT || action == Action.CANCEL || action == Action.REASSESS)
            require(c.reason() != null && !c.reason().isBlank() && c.reason().length() <= 500);
        Stage target = switch (action) {
            case CLAIM, ASSIGN -> INITIAL_REVIEW;
            case COMPLETE_INITIAL -> FEASIBILITY_REVIEW;
            case REQUIRE_SURVEY -> SURVEY;
            case WAIVE_SURVEY, REUSE_SURVEY, COMPLETE_SURVEY, REQUEST_CHANGES, WITHDRAW_PROPOSAL -> SCOPE_PREPARATION;
            case REQUEST_INFO, SEND_PROPOSAL -> WAITING_CUSTOMER_RESPONSE;
            case RESPOND, WITHDRAW_INFO -> s.resume();
            case ACCEPT_PROPOSAL, VERIFY_CONFIRMATION, INHERIT_CONFIRMATION -> SCOPE_CONFIRMATION;
            case COMPLETE_REVIEW -> READY_FOR_QUOTATION;
            case REASSESS -> c.reassessAt();
            case CANCEL, REJECT -> FINISHED;
        };
        require(target != null);
        OrderStatus status = switch (action) {
            case REQUEST_INFO -> OrderStatus.NEEDS_INFO;
            case CANCEL -> OrderStatus.CANCELLED;
            case REJECT -> OrderStatus.REJECTED;
            default -> OrderStatus.UNDER_REVIEW;
        };
        String manager = switch (action) {
            case CLAIM -> actor.id();
            case ASSIGN -> c.assignee();
            default -> s.manager();
        };
        Request request = opening ? (action == Action.REQUEST_INFO ? Request.INFORMATION : Request.PROPOSAL) : null;
        return new State(s.orderId(), s.customer(), manager, status, target,
                s.orderVersion()+1, s.workflowVersion()+1, opening ? s.stage() : null,
                request, opening ? c.requestId() : null, target == FINISHED ? null : dueAt);
    }

    private static void require(boolean valid) {
        if (!valid) throw new ApiException(ErrorCode.INVALID_REQUEST);
    }
}
