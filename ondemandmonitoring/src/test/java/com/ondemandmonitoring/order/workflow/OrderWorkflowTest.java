package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.enums.OrderStatus;
import java.util.EnumSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.Action.*;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.Stage.*;
import static com.ondemandmonitoring.role.enumeration.RoleCode.*;
import static org.junit.jupiter.api.Assertions.*;

class OrderWorkflowTest {
    private final Actor customer = new Actor("c", CUSTOMER);
    private final Actor manager = new Actor("m", MANAGER);
    private final Actor admin = new Actor("a", ADMIN);
    private final EnumSet<Stage> visited = EnumSet.of(SUBMITTED);
    private State state = new State("o","c",null,OrderStatus.PENDING,SUBMITTED,0,0,null,null,null,null);

    private Command command(Action action) {
        var request = action==REQUEST_INFO || action==SEND_PROPOSAL ? UUID.randomUUID() : state.requestId();
        return new Command("o",state.orderVersion(),state.workflowVersion(),action,request,
                action==ASSIGN ? "m" : null,action==REASSESS ? FEASIBILITY_REVIEW : null,"reason");
    }

    private void move(Actor actor, Action action, Stage expected) {
        assertTrue(view(state,actor).availableActions().contains(action));
        state = next(state,actor,command(action),null);
        assertEquals(expected,state.stage());
        visited.add(expected);
    }

    private void fails(Actor actor, Command c, ErrorCode code) {
        assertEquals(code,assertThrows(ApiException.class,()->next(state,actor,c,null)).getErrorCode());
    }

    @Test void coversNineStagesAndBothWaitKinds() {
        assertEquals(CLAIM,view(state,manager).primaryAction());
        assertNull(view(state,customer).primaryAction());
        move(manager,CLAIM,INITIAL_REVIEW);
        move(manager,COMPLETE_INITIAL,FEASIBILITY_REVIEW);
        move(manager,REQUIRE_SURVEY,SURVEY);
        move(manager,REQUEST_INFO,WAITING_CUSTOMER_RESPONSE);
        assertEquals(OrderStatus.NEEDS_INFO,state.status());
        assertEquals(CUSTOMER,view(state,manager).responsibleRole());
        fails(customer,command(ACCEPT_PROPOSAL),ErrorCode.INVALID_REQUEST);
        fails(customer,new Command("o",4,4,RESPOND,UUID.randomUUID(),null,null,null),ErrorCode.CONCURRENT_UPDATE);
        move(customer,RESPOND,SURVEY);
        assertNull(state.requestId());
        move(manager,COMPLETE_SURVEY,SCOPE_PREPARATION);
        move(manager,SEND_PROPOSAL,WAITING_CUSTOMER_RESPONSE);
        assertEquals(OrderStatus.UNDER_REVIEW,state.status());
        fails(customer,command(RESPOND),ErrorCode.INVALID_REQUEST);
        move(customer,REQUEST_CHANGES,SCOPE_PREPARATION);
        move(manager,SEND_PROPOSAL,WAITING_CUSTOMER_RESPONSE);
        move(customer,ACCEPT_PROPOSAL,SCOPE_CONFIRMATION);
        move(manager,COMPLETE_REVIEW,READY_FOR_QUOTATION);
        assertEquals(OrderStatus.UNDER_REVIEW,state.status());
        move(manager,REASSESS,FEASIBILITY_REVIEW);
        move(manager,REUSE_SURVEY,SCOPE_PREPARATION);
        move(manager,INHERIT_CONFIRMATION,SCOPE_CONFIRMATION);
        move(customer,CANCEL,FINISHED);
        assertEquals(OrderStatus.CANCELLED,state.status());
        assertEquals(EnumSet.allOf(Stage.class),visited);
        assertTrue(view(state,manager).availableActions().isEmpty());
        fails(customer,command(CANCEL),ErrorCode.INVALID_REQUEST);
    }

    @Test void checksRoleOwnershipStageAndBothVersions() {
        fails(new Actor("other",CUSTOMER),command(CANCEL),ErrorCode.ACCESS_DENIED);
        fails(new Actor("operator",STAFF),command(CLAIM),ErrorCode.ACCESS_DENIED);
        fails(admin,command(CLAIM),ErrorCode.ACCESS_DENIED);
        fails(manager,command(COMPLETE_REVIEW),ErrorCode.INVALID_REQUEST);
        fails(manager,new Command("other",0,0,CLAIM,null,null,null,null),ErrorCode.ACCESS_DENIED);
        fails(manager,new Command("o",1,0,CLAIM,null,null,null,null),ErrorCode.CONCURRENT_UPDATE);
        fails(manager,new Command("o",0,1,CLAIM,null,null,null,null),ErrorCode.CONCURRENT_UPDATE);
        move(admin,ASSIGN,INITIAL_REVIEW);
        fails(new Actor("other",MANAGER),command(COMPLETE_INITIAL),ErrorCode.ACCESS_DENIED);
        fails(admin,command(COMPLETE_INITIAL),ErrorCode.ACCESS_DENIED);
        fails(manager,new Command("o",1,1,REJECT,null,null,null," "),ErrorCode.INVALID_REQUEST);
        move(manager,COMPLETE_INITIAL,FEASIBILITY_REVIEW);
        move(manager,WAIVE_SURVEY,SCOPE_PREPARATION);
        move(manager,REJECT,FINISHED);
        assertEquals(OrderStatus.REJECTED,state.status());
    }
}
