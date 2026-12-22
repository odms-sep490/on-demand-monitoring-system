package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.order.objectservice.ObjectChecklistFeatures;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import java.util.EnumSet;
import java.util.Set;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.Action.*;

@Component
public class WorkflowFeatures {
    final boolean read;
    final boolean deadlineJob;
    final boolean deadlines;
    private final boolean files;
    private boolean rework;
    private final boolean retention;
    final boolean autoClosure;
    private final Set<Action> enabled = EnumSet.noneOf(Action.class);

    public WorkflowFeatures(Environment env) {
        var base = ObjectChecklistFeatures.resolve(env);
        read = env.getProperty("odms.order-v2.enabled", Boolean.class, false) && base.enabled()
                && !env.getProperty("odms.object-checklists.snapshot-sandbox", Boolean.class, false);
        files = read && flag(env,"files");
        deadlines=read&&flag(env,"deadline");
        deadlineJob=deadlines&&flag(env,"deadline-job")&&flag(env,"notification");
        retention=files&&flag(env,"lifecycle")&&flag(env,"retention");
        autoClosure=deadlineJob&&flag(env,"lifecycle")&&flag(env,"auto-closure");
        if (!read || !base.review() || !flag(env,"review")) return;
        if (flag(env,"assignment")) enabled.addAll(Set.of(CLAIM, ASSIGN));
        enabled.addAll(Set.of(COMPLETE_INITIAL, REJECT, CANCEL, REASSESS));
        if (flag(env,"supplement")) enabled.addAll(Set.of(REQUEST_INFO, RESPOND));
        if (flag(env,"supplement") && flag(env,"field-request")) enabled.add(WITHDRAW_INFO);
        if (flag(env,"survey") && flag(env,"appointment") && flag(env,"report"))
            enabled.addAll(Set.of(REQUIRE_SURVEY, COMPLETE_SURVEY, WAIVE_SURVEY, REUSE_SURVEY));
        if (flag(env,"confirmation")) {
            enabled.add(INHERIT_CONFIRMATION);
            if (flag(env,"proposal")) enabled.addAll(Set.of(SEND_PROPOSAL, ACCEPT_PROPOSAL, REQUEST_CHANGES));
            if (flag(env,"proposal")&&flag(env,"offer"))enabled.add(WITHDRAW_PROPOSAL);
            rework=files && enabled.contains(WITHDRAW_PROPOSAL) && flag(env,"preflight") && flag(env,"submit") && flag(env,"rework");
            if(files && enabled.contains(WITHDRAW_PROPOSAL) && flag(env,"offline-confirmation"))
                enabled.add(VERIFY_CONFIRMATION);
            if (flag(env,"readiness") && enabled.contains(COMPLETE_SURVEY))
                enabled.add(COMPLETE_REVIEW);
        }
    }

    private static boolean flag(Environment env, String module) {
        return env.getProperty("odms.order-v2."+module+"-enabled", Boolean.class, false);
    }

    public boolean retentionEnabled(){return retention;}
    public boolean reworkEnabled(){return rework;}
    public boolean fieldRequests(){return allows(Action.WITHDRAW_INFO);}

    public boolean filesEnabled(String kind) {
        return files && switch (kind) {
            case "DRAFT" -> true;
            case "SURVEY" -> allows(Action.COMPLETE_SURVEY);
            case "CONFIRMATION" -> allows(VERIFY_CONFIRMATION);
            case "SUPPLEMENT" -> allows(Action.RESPOND);
            default -> false;
        };
    }

    boolean allows(Action action) {
        return action != null && enabled.contains(action);
    }

    View filter(View view) {
        var allowed = view.availableActions().stream().filter(this::allows).toList();
        boolean blocked = view.primaryAction()!=null && !allows(view.primaryAction());
        return new View(view.stage(),view.status(),view.responsibleRole(),view.dueAt(),
                view.orderVersion(),view.workflowVersion(),blocked ? null : view.primaryAction(),
                allowed,blocked ? Block.MODULE_DISABLED : view.blockedReason());
    }
}
