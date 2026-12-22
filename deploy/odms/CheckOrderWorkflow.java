import com.ondemandmonitoring.order.workflow.OrderIntake;
import com.ondemandmonitoring.order.draft.ManagerChecklistReview;
import com.ondemandmonitoring.order.workflow.QuoteReadiness;
import com.ondemandmonitoring.order.workflow.OrderFeasibility;
import com.ondemandmonitoring.order.workflow.SurveyAppointments;
import com.ondemandmonitoring.order.workflow.SurveyPlanning;
import com.ondemandmonitoring.order.workflow.SurveyReports;
import com.ondemandmonitoring.order.workflow.ManagerProposalDrafts;
import com.ondemandmonitoring.order.workflow.ProposalServices;
import com.ondemandmonitoring.order.workflow.ScopeOffers;
import com.ondemandmonitoring.order.workflow.OfflineConfirmations;
import com.ondemandmonitoring.order.workflow.OrderLifecycle;
import com.ondemandmonitoring.order.workflow.OrderClosure;
import com.ondemandmonitoring.order.workflow.WorkflowDeadlines;
import com.ondemandmonitoring.order.workflow.WorkCalendar;
import com.ondemandmonitoring.order.workflow.OrderSupplements;
import com.ondemandmonitoring.order.workflow.SurveyReports.*;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import java.util.List;
import java.util.Optional;
import com.ondemandmonitoring.order.workflow.OrderIntake.Op;
import com.ondemandmonitoring.order.files.OrderFiles;
import com.ondemandmonitoring.media.cleanup.*;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.workflow.OrderWorkflowService;
import com.ondemandmonitoring.order.workflow.WorkflowFeatures;
import com.ondemandmonitoring.order.workflow.WorkflowOutbox;
import org.springframework.mock.env.MockEnvironment;
import com.ondemandmonitoring.role.domain.Role;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.*;
import static com.ondemandmonitoring.order.workflow.OrderWorkflow.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class CheckOrderWorkflow {
    static void sample(String name,Runnable read){
        long[] times=new long[20];
        for(int i=0;i<times.length;i++){
            long start=System.nanoTime();
            read.run();
            times[i]=System.nanoTime()-start;
        }
        java.util.Arrays.sort(times);
        var runtime=Runtime.getRuntime();
        System.out.printf(java.util.Locale.ROOT,
            "P534 JDBC %s n=20 p50_ms=%.2f p95_ms=%.2f heap_mib=%d%n",
            name,times[9]/1e6,times[18]/1e6,(runtime.totalMemory()-runtime.freeMemory())>>20);
    }
    static class Session extends AuthenticatedUserResolver {
        User actor = new User();
        Session() { super(null,null); }
        void use(String id, RoleCode role) {
            actor.setId(id);
            actor.setRole(Role.builder().code(role).build());
        }
        public User getCurrentUser() { return actor; }
    }

    public static void main(String[] args) throws Exception {
        if (!args[0].matches("[1-9][0-9]{3,4}") || !args[1].matches("odms_p501_(clean_)?copy"))
            throw new IllegalArgumentException("Disposable DB only");
        var ds = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:"+args[0]+"/"+args[1],
                "postgres",System.getenv("P501_PASSWORD"));
        var db = new JdbcTemplate(ds);
        var session = new Session();
        var env = new MockEnvironment();
        for (String name : new String[]{"odms.objects.scope-read-enabled","odms.object-services.read-enabled",
                "odms.object-services.review-enabled","odms.object-checklists.enabled","odms.object-checklists.review-enabled",
                "odms.order-v2.enabled","odms.order-v2.review-enabled","odms.order-v2.assignment-enabled",
                "odms.order-v2.supplement-enabled","odms.order-v2.field-request-enabled","odms.order-v2.survey-enabled","odms.order-v2.appointment-enabled",
                "odms.order-v2.report-enabled","odms.order-v2.confirmation-enabled","odms.order-v2.readiness-enabled",
                "odms.order-v2.proposal-enabled","odms.order-v2.offer-enabled",
                "odms.order-v2.deadline-enabled","odms.order-v2.deadline-job-enabled","odms.order-v2.notification-enabled"})
            env.setProperty(name,"true");
        assertFalse(new WorkflowFeatures(env).filesEnabled("CONFIRMATION"));
        env.setProperty("odms.order-v2.offline-confirmation-enabled","true");
        env.setProperty("odms.order-v2.rework-enabled","true");
        env.setProperty("odms.order-v2.lifecycle-enabled","true");
        env.setProperty("odms.order-v2.retention-enabled","true");
        env.setProperty("odms.order-v2.auto-closure-enabled","true");
        env.setProperty("odms.order-v2.submit-enabled","true");
        env.setProperty("odms.order-v2.preflight-enabled","true");
        env.setProperty("odms.order-v2.files-enabled","true");
        var service = new OrderWorkflowService(db,session,new WorkflowFeatures(env));
        env.setProperty("odms.order-v2.files-enabled","false");
        var sql = Files.readString(Path.of(args[2]));
        new TransactionTemplate(new DataSourceTransactionManager(ds)).executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            db.execute("SET LOCAL odms.isolated_test='on'; SET LOCAL odms.workflow_java_test='on'");
            assertEquals(0,db.queryForObject("select count(*) from order_workflows",Integer.class));
            if(args[1].equals("odms_p501_copy"))db.execute("SET LOCAL odms.quote_fixture='on'");
            db.execute(sql.substring(sql.indexOf("DO $$"),sql.lastIndexOf("END $$;")+7));
            var id = db.queryForObject("select id from orders where id like 'snapshot-%'",String.class);
            var customer = "p504-customer";
            db.update("""
                insert into users(email_verified,is_active,created_at,version,role_id,full_name,email,id)
                select true,true,now(),0,role_id,'Synthetic customer','p504@example.invalid',?
                from roles where code='CUSTOMER'
                """,customer);
            db.update("update orders set user_id=? where id=?",customer,id);
            session.use(customer,RoleCode.CUSTOMER);
            db.execute("savepoint scheduled_stages");
            scheduledStages(db,session,service,new WorkflowFeatures(env),id);
            db.execute("rollback to savepoint scheduled_stages");
            session.use(customer,RoleCode.CUSTOMER);
            service.initialize(id,null,UUID.randomUUID());
            assertNull(service.describe(id).orElseThrow().dueAt());
            assertEquals("SUBMITTED",service.history(id,null).getFirst().eventType());
            db.execute("SET CONSTRAINTS ALL IMMEDIATE; SET CONSTRAINTS ALL DEFERRED");
            db.execute("""
                insert into roles(is_active,is_system_role,created_at,updated_at,role_id,code,name)
                values(true,false,now(),now(),gen_random_uuid(),'MANAGER','Manager') on conflict(code) do nothing;
                insert into users(email_verified,is_active,created_at,version,role_id,full_name,email,id)
                select true,true,now(),0,role_id,'Synthetic manager','p502@example.invalid','p502-manager'
                from roles where code='MANAGER'
                """);
            session.use("p502-manager",RoleCode.MANAGER);
            var beforeIntake=tx.createSavepoint();
            env.setProperty("odms.order-v2.files-enabled","true");
            intake(db,session,id,service,new WorkflowFeatures(env));
            env.setProperty("odms.order-v2.files-enabled","false");
            tx.rollbackToSavepoint(beforeIntake);
            session.use("p502-manager",RoleCode.MANAGER);
            var claim = new Command(id,0,0,CLAIM,null,null,null,null);
            assertThrows(ApiException.class,()->service.history(id,null));
            assertEquals(CLAIM,service.describe(id).orElseThrow().primaryAction());
            var operation = UUID.randomUUID();
            assertThrows(ApiException.class,()->service.advance(operation,claim,null,(s,c)->{
                throw new ApiException(ErrorCode.INVALID_REQUEST);
            }));
            assertEquals(0,db.queryForObject("select count(*) from order_workflow_operations where order_id=?",Integer.class,id));
            assertEquals(0,service.describe(id).orElseThrow().workflowVersion());
            OrderWorkflowService.Preconditions checked = (s,c)->assertEquals(id,s.orderId());
            var receipt = service.advance(operation,claim,null,checked);
            assertEquals(receipt,service.advance(operation,claim,null,(s,c)->fail("Retry called handler")));
            assertEquals(2,service.history(id,null).size());
            assertEquals(1,service.history(id,2L).size());
            var point = tx.createSavepoint();
            service.advance(UUID.randomUUID(),new Command(id,1,1,COMPLETE_INITIAL,null,null,null,"private"),null,checked);
            assertEquals(3,service.history(id,null).size());
            session.use(customer,RoleCode.CUSTOMER);
            assertEquals(2,service.history(id,null).size());
            session.use("other",RoleCode.CUSTOMER);
            assertThrows(ApiException.class,()->service.history(id,null));
            session.use("p502-manager",RoleCode.MANAGER);
            tx.rollbackToSavepoint(point);
            assertEquals(2,service.history(id,null).size());
            assertEquals(ErrorCode.CONCURRENT_UPDATE,
                    assertThrows(ApiException.class,()->service.advance(operation,
                            new Command(id,0,0,CLAIM,null,null,null,"changed"),null,checked)).getErrorCode());
            assertEquals(ErrorCode.CONCURRENT_UPDATE,
                    assertThrows(ApiException.class,()->service.advance(UUID.randomUUID(),claim,null,checked)).getErrorCode());
            session.use("p502-manager", RoleCode.ADMIN);
            assertEquals(ErrorCode.ACCESS_DENIED,
                    assertThrows(ApiException.class,()->service.advance(operation,claim,null,checked)).getErrorCode());
            session.use("unassigned", RoleCode.MANAGER);
            assertEquals(ErrorCode.ACCESS_DENIED,
                    assertThrows(ApiException.class,()->service.advance(operation,claim,null,checked)).getErrorCode());
            session.use("p502-manager", RoleCode.MANAGER);
            env.setProperty("odms.order-v2.supplement-enabled","false");
            var restricted = new OrderWorkflowService(db,session,new WorkflowFeatures(env));
            assertFalse(restricted.describe(id).orElseThrow().availableActions().contains(REQUEST_INFO));
            assertEquals(ErrorCode.ACCESS_DENIED,assertThrows(ApiException.class,()->restricted.advance(
                    UUID.randomUUID(),new Command(id,1,1,REQUEST_INFO,UUID.randomUUID(),null,null,null),null,checked)).getErrorCode());
            assertEquals(ErrorCode.INVALID_REQUEST,assertThrows(ApiException.class,()->service.advance(
                    UUID.randomUUID(),new Command(id,1,1,COMPLETE_REVIEW,null,null,null,null),null,checked)).getErrorCode());
            var key = UUID.randomUUID();
            service.advance(UUID.randomUUID(),new Command(id,1,1,REQUEST_INFO,key,null,null,"private note"),
                    java.time.Instant.now().plusSeconds(7200),checked);
            // A separate consumer must see nothing until the enclosing transaction commits.
            var outside = new TransactionTemplate(new DataSourceTransactionManager(ds));
            outside.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            outside.setReadOnly(true);
            outside.executeWithoutResult(read -> {
                assertEquals(0,db.queryForObject("select count(*) from order_workflow_events",Integer.class));
                assertEquals(0,db.queryForObject("select count(*) from order_workflow_outbox",Integer.class));
            });
            assertEquals(0,db.update("""
                insert into order_workflow_outbox(event_id,recipient_id,recipient_role,channel,milestone)
                select event_id,recipient_id,recipient_role,channel,milestone from order_workflow_outbox
                on conflict do nothing
                """));
            var immutable = tx.createSavepoint();
            assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                    () -> db.update("update order_workflow_events set event_type='CHANGED' where order_id=?",id));
            tx.rollbackToSavepoint(immutable);
            var calls = new java.util.ArrayList<UUID>();
            var worker = new WorkflowOutbox(db,java.util.Optional.of(message -> {
                calls.add(message.id());
                if (calls.size()==1) throw new IllegalStateException("simulated email failure");
            }),new WorkflowFeatures(env));
            worker.dispatch();
            assertEquals(1,calls.size());
            assertEquals(2,worker.inbox(customer,20).size());
            var progress=new com.ondemandmonitoring.order.workflow.WorkflowProgress(db,service,session);
            session.use("foreign",RoleCode.CUSTOMER);
            assertThrows(ApiException.class,()->progress.summary(id));
            session.use(customer,RoleCode.CUSTOMER);
            var inbox=progress.summary(id).getData();
            assertEquals(2,inbox.unread().size());
            assertEquals(0,progress.mark(id,List.of(UUID.randomUUID())).getData());
            assertEquals(2,progress.mark(id,inbox.unread()).getData());
            assertEquals(0,progress.mark(id,inbox.unread()).getData());
            assertTrue(progress.summary(id).getData().unread().isEmpty());
            session.use("p502-manager",RoleCode.MANAGER);
            System.out.println("Workflow progress, private read receipts and replay OK");
            assertEquals(1,db.queryForObject("select count(*) from order_workflow_outbox where state='PENDING' and channel='EMAIL' and attempts=1",Integer.class));
            db.update("update order_workflow_outbox set next_attempt_at=now() where channel='EMAIL'");
            worker.dispatch();
            assertEquals(2,calls.size());
            assertEquals(calls.getFirst(),calls.getLast());
            assertEquals(2,worker.inbox(customer,20).size());
            assertEquals(3,db.queryForObject("select count(*) from order_workflow_outbox where state='DELIVERED'",Integer.class));
            assertEquals(receipt,service.advance(operation,claim,null,checked));
            db.update("""
                update order_workflow_operations set created_at=now()-interval '8 days',
                 expires_at=now()-interval '1 day' where order_id=? and operation_id=?
                """,id,operation);
            assertEquals(ErrorCode.CONCURRENT_UPDATE,
                    assertThrows(ApiException.class,()->service.advance(operation,claim,null,checked)).getErrorCode());
            assertEquals(2,service.describe(id).orElseThrow().workflowVersion());
            db.execute("SET CONSTRAINTS ALL IMMEDIATE; SET CONSTRAINTS ALL DEFERRED");
            session.use(customer,RoleCode.CUSTOMER);
            assertFalse(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(service.history(id,null)).contains("private note"));
            assertEquals(1,db.queryForObject("select count(*) from order_workflow_audit where internal_note='private note'",Integer.class));
            env.setProperty("odms.order-v2.files-enabled","true");
            assertFalse(new WorkflowFeatures(env).filesEnabled("SUPPLEMENT"));
            env.setProperty("odms.order-v2.supplement-enabled","true");
            try { attachments(db,session,id,customer,key,new WorkflowFeatures(env)); }
            catch(Exception e) { throw new AssertionError(e); }
            var resumed = service.advance(operation,new Command(id,2,2,RESPOND,key,null,null,null),null,checked);
            assertEquals(Stage.INITIAL_REVIEW,resumed.stage());
            var closed = service.advance(UUID.randomUUID(),new Command(id,3,3,CANCEL,null,null,null,"test"),null,checked);
            assertEquals(4,db.queryForObject("select count(*) from order_workflow_operations where order_id=?",Integer.class,id));
            assertEquals(3,db.queryForObject("select count(*) from order_workflow_operations where order_id=? and expires_at>now()",Integer.class,id));
            assertEquals(Stage.FINISHED,closed.stage());
            assertEquals(4,closed.orderVersion());
            assertEquals(4,closed.workflowVersion());
            assertEquals(java.util.List.of(5L,4L,3L,2L,1L),service.history(id,null).stream().map(e->e.sequence()).toList());
            assertEquals(5,db.queryForObject("select count(*) from order_workflow_audit",Integer.class));
            assertEquals(5,db.queryForObject("select count(*) from order_workflow_outbox",Integer.class));
            db.update("update users set is_active=false where id='p502-manager'");
            worker.dispatch();
            assertTrue(worker.inbox("p502-manager",20).isEmpty());
            assertEquals(2,db.queryForObject("select count(*) from order_workflow_outbox where state='CANCELLED'",Integer.class));
            db.execute("SET CONSTRAINTS ALL IMMEDIATE");
            assertTrue(db.queryForObject("select review_by is null and order_status='CANCELLED' from orders where id=?",
                    Boolean.class,id));
        });
        assertEquals(0,db.queryForObject("select count(*) from order_workflows",Integer.class));
        assertEquals(0,db.queryForObject("select count(*) from order_workflow_operations",Integer.class));
        for (var table : java.util.List.of("order_workflow_events","order_workflow_audit","order_workflow_outbox"))
            assertEquals(0,db.queryForObject("select count(*) from "+table,Integer.class));
        System.out.println("Workflow JDBC checks rolled back");
        // Separate transactions need committed fixtures. Only use the disposable, schema-only database.
        if(args[1].equals("odms_p501_clean_copy")) race(db,sql,new WorkflowFeatures(env));
    }

    static void race(JdbcTemplate db,String sql,WorkflowFeatures flags) throws Exception {
        var tx=new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        var id=tx.execute(status->{
            db.execute("SET LOCAL odms.isolated_test='on'; SET LOCAL odms.workflow_java_test='on'");
            db.execute(sql.substring(sql.indexOf("DO $$"),sql.lastIndexOf("END $$;")+7));
            var order=db.queryForObject("select id from orders where id like 'snapshot-%'",String.class);
            var session=new Session();
            session.use("synthetic",RoleCode.CUSTOMER);
            db.execute("""
                insert into order_work_calendars(revision,actor_id,enabled,weekdays,opens,closes,holidays,stage_minutes)
                values(1,'synthetic',true,'[1,2,3,4,5]',480,1020,'[]','{"SUBMITTED":30}')
                """);
            new OrderWorkflowService(db,session,flags).initialize(order,null,UUID.randomUUID());
            db.update("""
                insert into order_deadline_events(order_id,workflow_version,revision,actor_id,action,due_at,remaining_seconds,
                  pending,reason,calendar_revision) values(?,0,1,'synthetic','RESUME',now()-interval '1 minute',0,false,'Race fixture',1)
                """,order);
            db.execute("""
                insert into order_work_calendars(revision,actor_id,enabled,weekdays,opens,closes,holidays)
                values(2,'synthetic',false,'[1,2,3,4,5]',480,1020,'[]')
                """);
            db.execute("""
                insert into roles(is_active,is_system_role,created_at,updated_at,role_id,code,name)
                values(true,false,now(),now(),gen_random_uuid(),'MANAGER','Manager');
                insert into users(email_verified,is_active,created_at,version,role_id,full_name,email,id)
                select true,true,now(),0,role_id,n,n||'@example.invalid',n
                from roles cross join (values ('race-a'),('race-b')) as names(n) where code='MANAGER'
                """);
            return order;
        });
        var scope=db.queryForObject("select current_id from order_scope_heads where order_id=?",UUID.class,id);
        var start=new java.util.concurrent.CyclicBarrier(2);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var workers=java.util.stream.IntStream.range(0,2).mapToObj(i->pool.submit(()->{
                var session=new Session();
                var timers=new WorkflowDeadlines(db,new OrderWorkflowService(db,session,flags),session,flags);
                tx.executeWithoutResult(status->{
                    db.execute("SET LOCAL lock_timeout='10s'");
                    try{start.await(10,java.util.concurrent.TimeUnit.SECONDS);}
                    catch(Exception ex){throw new IllegalStateException(ex);}
                    timers.remind();
                });
            })).toList();
            for(var worker:workers)worker.get();
        }
        assertEquals(1,db.queryForObject("select count(*) from order_stage_escalations where order_id=?",Integer.class,id));
        assertEquals(1,db.queryForObject("select count(*) from order_deadline_alerts where order_id=?",Integer.class,id));
        System.out.println("Two concurrent SLA workers, one milestone and one escalation OK");
        try(var executor=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var attempts=List.of("race-a","race-b").stream().map(name->executor.submit(()->{
                var session=new Session();
                session.use(name,RoleCode.MANAGER);
                var api=new OrderIntake(db,session,new OrderWorkflowService(db,session,flags),flags);
                var claim=new OrderIntake.Input(UUID.randomUUID(),Op.CLAIM,0,0,scope,null,null,null,null,null);
                try{
                    return tx.execute(status->{
                        db.execute("SET LOCAL lock_timeout='10s'");
                        try{start.await(10,java.util.concurrent.TimeUnit.SECONDS);}
                        catch(Exception e){throw new IllegalStateException(e);}
                        api.apply(id,claim);
                        return 1;
                    });
                }catch(ApiException e){
                    assertEquals(ErrorCode.CONCURRENT_UPDATE,e.getErrorCode());
                    return 0;
                }
            })).toList();
            assertEquals(1,attempts.getFirst().get()+attempts.getLast().get());
        }
        assertEquals(1,db.queryForObject("""
            select count(*) from order_manager_assignments a join order_workflows w using(order_id,manager_id)
            where a.ended_at is null and w.order_id=? and w.workflow_version=1
            """,Integer.class,id));
        System.out.println("Two concurrent manager claims, one assignment OK");
        bookingRace(db,tx,flags,id,sql);
    }

    static void bookingRace(JdbcTemplate db,TransactionTemplate tx,WorkflowFeatures flags,String id,String sql) throws Exception {
        var manager=db.queryForObject("select manager_id from order_workflows where order_id=?",String.class,id);
        var session=new Session();
        var workflow=new OrderWorkflowService(db,session,flags);
        var api=new SurveyAppointments(db,session,workflow,flags);
        var now=java.time.OffsetDateTime.now().withNano(0);
        var slot=new SurveyAppointments.Slot(now.plusDays(1),now.plusDays(1).plusHours(1));
        var requests=tx.execute(status->{
            db.execute("SET LOCAL odms.isolated_test='on'; SET LOCAL odms.workflow_java_test='on'");
            db.execute("""
                insert into users(email_verified,is_active,created_at,version,role_id,full_name,email,id)
                select true,true,now(),0,role_id,'Customer B','b@example.invalid','customer-b' from roles where code='CUSTOMER'
                """);
            // Reuse the catalog rules of the first fixture, but create fresh object and service identities.
            db.execute(sql.substring(sql.indexOf("DO $$"),sql.indexOf(" SELECT id INTO STRICT actor"))+"""
                actor:='customer-b';
                select profile_id,id into profile,optional_rule from service_checklist_object_rules where code='GEN02' order by id desc limit 1;
                select id into rule from service_checklist_object_rules where code='GEN01' and profile_id=profile order by id desc limit 1;
                select profile_id,id into profile2,rule2 from service_checklist_object_rules where code='GEN01' and profile_id<>profile order by id desc limit 1;
                service:=jsonb_build_object('applicationId',app,'objectId',obj,'sourceType','CATALOG','serviceId',profile);
                """+sql.substring(sql.indexOf(" service2:="),sql.indexOf(" IF to_regclass('order_workflows')")).replace("'snapshot-test'","'second-test'")+" END $$;");
            var other=db.queryForObject("select id from orders where user_id='customer-b'",String.class);
            session.use("customer-b",RoleCode.CUSTOMER);
            workflow.initialize(other,null,UUID.randomUUID());
            session.use(manager,RoleCode.MANAGER);
            var pending=new java.util.HashMap<String,SurveyAppointments.Input>();
            for(String order:List.of(id,other)){
                var scope=db.queryForObject("select current_id from order_scope_heads where order_id=?",UUID.class,order);
                if(order.equals(other))new OrderIntake(db,session,workflow,flags).apply(order,
                    new OrderIntake.Input(UUID.randomUUID(),Op.CLAIM,0,0,scope,null,null,null,null,null));
                var key=UUID.randomUUID();
                db.update("""
                    insert into order_feasibility_reviews(id,order_id,scope_id,actor_id,checked_at,source,assessment,evidence,valid_until,outcome)
                    values(?,?,?,?,now(),'test','{}','visit',current_date+5,'SURVEY')
                    """,key,order,scope,manager);
                db.update("""
                    insert into order_feasibility_targets(review_id,scope_id,object_id,accessible,feasible,responsible,conditions,cost_impact)
                    select ?,revision_id,object_id,true,true,'manager','gate','none' from order_monitoring_object_versions where revision_id=?
                    """,key,scope);
                db.update("insert into order_survey_cases(id,scope_id) values(?,?)",key,scope);
                db.update("""
                    insert into order_survey_targets(case_id,scope_id,object_id,application_id,decision,reason)
                    select ?,revision_id,object_id,application_id,'REQUIRED','visit' from order_object_services where revision_id=?
                    """,key,scope);
                workflow.advance(UUID.randomUUID(),new Command(order,1,1,COMPLETE_INITIAL,null,null,null,null),null,(s,c)->{});
                workflow.advance(UUID.randomUUID(),new Command(order,2,2,REQUIRE_SURVEY,null,null,null,null),null,(s,c)->{});
                var proposal=UUID.randomUUID();
                api.change(order,new SurveyAppointments.Input(proposal,key,3,SurveyAppointments.Op.PROPOSE,null,null,
                    List.of(slot),now.plusHours(4),"Reception","Gate A","Call ahead",null));
                pending.put(order,new SurveyAppointments.Input(UUID.randomUUID(),key,4,SurveyAppointments.Op.CONFIRM,proposal,1,
                    null,null,null,null,null,null));
            }
            return pending;
        });
        var start=new java.util.concurrent.CyclicBarrier(2);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var results=requests.entrySet().stream().map(entry->pool.submit(()->{
                var customer=new Session();
                customer.use(entry.getKey().equals(id)?"synthetic":"customer-b",RoleCode.CUSTOMER);
                var calendar=new SurveyAppointments(db,customer,new OrderWorkflowService(db,customer,flags),flags);
                try{
                    start.await(10,java.util.concurrent.TimeUnit.SECONDS);
                    tx.executeWithoutResult(status->calendar.change(entry.getKey(),entry.getValue()));
                    return 1;
                }catch(ApiException ex){
                    assertEquals(ErrorCode.CONCURRENT_UPDATE,ex.getErrorCode());
                    return 0;
                }
            })).toList();
            assertEquals(1,results.getFirst().get()+results.getLast().get());
        }
        assertEquals(1,db.queryForObject("select count(*) from user_schedules where staff_id=?",Integer.class,manager));
        System.out.println("Two customers, two orders, one manager, one confirmed schedule OK");
    }

    static void intake(JdbcTemplate db,Session session,String id,OrderWorkflowService service,WorkflowFeatures flags){
        db.execute("""
            insert into users(email_verified,is_active,created_at,version,role_id,full_name,email,id)
            select true,true,now(),0,role_id,'Second manager','intake@example.invalid','second'
            from roles where code='MANAGER'
            """);
        var api=new OrderIntake(db,session,service,flags);
        var item=api.queue("FREE",0).getData().orders().getFirst();
        sample("manager",()->assertFalse(api.queue("FREE",0).getData().orders().isEmpty()));
        for(String filter:List.of("CUSTOMER","SURVEY","SCOPE","READY"))
            assertTrue(api.queue(filter,0).getData().orders().isEmpty());
        var scope=(UUID)item.get("scope");
        var claim=new OrderIntake.Input(UUID.randomUUID(),Op.CLAIM,0,0,scope,null,null,null,null,null);
        api.apply(id,claim);
        api.apply(id,claim);
        session.use("second",RoleCode.MANAGER);
        assertThrows(ApiException.class,()->api.apply(id,claim));
        assertTrue(api.queue("ALL",0).getData().orders().isEmpty());
        session.use("p502-manager",RoleCode.MANAGER);
        var offer=new OrderIntake.Input(UUID.randomUUID(),Op.OFFER,1,1,scope,"second",null,"transfer",null,null);
        api.apply(id,offer);
        var accept=new OrderIntake.Input(UUID.randomUUID(),Op.ACCEPT,2,2,scope,null,offer.operation(),"OK",null,null);
        assertThrows(ApiException.class,()->api.apply(id,accept));
        session.use("second",RoleCode.MANAGER);
        assertEquals(1,api.queue("INBOX",0).getData().orders().size());
        api.apply(id,accept);
        assertEquals(1,db.queryForObject("select count(*) from order_manager_assignments where ended_at is null",Integer.class));
        assertTrue(api.comparison(id).getData().isEmpty());
        session.use("p502-manager",RoleCode.MANAGER);
        var clear=new OrderIntake.Input(UUID.randomUUID(),Op.CLEAR,3,3,scope,null,null,"checked",
                java.util.EnumSet.allOf(OrderIntake.Group.class),null);
        assertThrows(ApiException.class,()->api.apply(id,clear));
        session.use("second",RoleCode.MANAGER);
        api.apply(id,clear);
        assertEquals(Stage.FEASIBILITY_REVIEW,service.describe(id).orElseThrow().stage());
        var areas=new MonitoringAreaService(null,null){
            boolean restricted=true;
            public Result check(org.locationtech.jts.geom.Polygon p){
                return restricted?new Result("WARNING",100d,"Test",null,List.of("RESTRICTED"),List.of(),List.of()):checkRegion(p);
            }
            public Result checkRegion(org.locationtech.jts.geom.Polygon p){
                return new Result("VALID",100d,"Test",null,List.of(),List.of(),List.of());
            }
        };
        var review=new OrderFeasibility(db,session,service,flags,areas,
                new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource())));
        var object=(UUID)review.preview(id,scope).getData().targets().getFirst().get("object_id");
        var targets=List.of(new OrderFeasibility.Target(object,true,true,"manager","gate","none"));
        var date=java.time.LocalDate.now().plusDays(7);
        var invalid=new OrderFeasibility.Input(UUID.randomUUID(),scope,4,4,date,"test",targets,true);
        assertThrows(ApiException.class,()->review.assess(id,invalid));
        var hold=new OrderFeasibility.Input(UUID.randomUUID(),scope,4,4,date,"test",targets,false);
        review.assess(id,hold);
        review.assess(id,hold);
        assertEquals("test",review.preview(id,scope).getData().evidence());
        areas.restricted=false;
        assertTrue(review.preview(id,scope).getData().candidates().isEmpty());
        db.execute("SAVEPOINT previous_visit");
        var source=UUID.randomUUID();
        var report=UUID.randomUUID();
        db.update("""
            insert into order_feasibility_reviews(id,order_id,scope_id,actor_id,checked_at,source,assessment,evidence,valid_until,outcome)
            values(?,?,?,'second',now()-interval '1 day','test','{}','previous visit',?,'SURVEY')
            """,source,id,scope,date);
        db.update("""
            insert into order_feasibility_targets(review_id,scope_id,object_id,accessible,feasible,responsible,conditions,cost_impact)
            values(?,?,?,true,true,'manager','gate','none')
            """,source,scope,object);
        db.update("insert into order_survey_cases(id,scope_id) values(?,?)",source,scope);
        db.update("""
            insert into order_survey_targets(case_id,scope_id,object_id,application_id,decision,reason)
            select ?,revision_id,object_id,application_id,'REQUIRED','original' from order_object_services where revision_id=?
            """,source,scope);
        db.update("insert into order_survey_report_revisions values(?,?,1,current_date-1,?,now(),null)",report,source,date.minusDays(2));
        db.update("insert into order_survey_report_coverage select ?,case_id,application_id from order_survey_targets where case_id=?",report,source);
        var matches=review.preview(id,scope).getData().candidates();
        assertEquals(2,matches.size());
        db.execute("""
            DO $$ BEGIN
                UPDATE order_survey_report_revisions SET valid_until=valid_until+1;
                RAISE EXCEPTION 'Original expiry was extended';
            EXCEPTION WHEN check_violation THEN NULL; END $$;
            """);
        var reuse=matches.stream().map(r->new SurveyPlanning.Choice((UUID)r.get("application_id"),SurveyPlanning.Decision.REUSED,"same service",report)).toList();
        db.execute("SAVEPOINT all_services");
        var all=new OrderFeasibility.Input(UUID.randomUUID(),scope,5,5,date,"all",targets,true,0L,reuse);
        review.assess(id,all);
        assertEquals(Stage.SCOPE_PREPARATION,service.describe(id).orElseThrow().stage());
        assertEquals(date.minusDays(2),db.queryForObject("select max(effective_until) from order_survey_targets where case_id=?",java.time.LocalDate.class,all.operation()));
        db.execute("ROLLBACK TO SAVEPOINT all_services");
        var partial=List.of(reuse.getFirst(),new SurveyPlanning.Choice(reuse.getLast().applicationId(),SurveyPlanning.Decision.REQUIRED,"new",null));
        review.assess(id,new OrderFeasibility.Input(UUID.randomUUID(),scope,5,5,date,"partial",targets,true,0L,partial));
        assertEquals(Stage.SURVEY,service.describe(id).orElseThrow().stage());
        db.execute("ROLLBACK TO SAVEPOINT all_services");
        db.update("insert into order_survey_policy(version,coverage,age_days,travel_minutes,waiver) values(1,100,30,30,true)");
        var waived=reuse.stream().map(c->new SurveyPlanning.Choice(c.applicationId(),SurveyPlanning.Decision.WAIVED,"verified",report)).toList();
        review.assess(id,new OrderFeasibility.Input(UUID.randomUUID(),scope,5,5,date,"waive",targets,true,1L,waived));
        assertEquals(Stage.SCOPE_PREPARATION,service.describe(id).orElseThrow().stage());
        db.execute("ROLLBACK TO SAVEPOINT all_services");
        db.update("update order_survey_report_revisions set revoked_at=now() where id=?",report);
        assertTrue(review.preview(id,scope).getData().candidates().isEmpty());
        db.execute("ROLLBACK TO SAVEPOINT previous_visit");
        System.out.println("Original expiry, mixed coverage, full reuse, waiver and revocation OK");
        var survey=new OrderFeasibility.Input(UUID.randomUUID(),scope,5,5,date,"survey",targets,true);
        review.assess(id,survey);
        review.assess(id,survey);
        assertEquals(Stage.SURVEY,service.describe(id).orElseThrow().stage());
        assertEquals(2,review.survey(id,scope).getData().size());
        appointments(db,session,service,flags,id,survey.operation());
        session.use("p502-manager",RoleCode.MANAGER);
        assertThrows(ApiException.class,()->review.survey(id,scope));
        session.use("second",RoleCode.MANAGER);
        System.out.println("Feasibility restriction, saved conditions, replay and survey OK");
        db.execute("SET CONSTRAINTS ALL IMMEDIATE");
        System.out.println("Assignment, transfer, stale ownership, initial review OK");
    }

    static void appointments(JdbcTemplate db,Session session,OrderWorkflowService service,WorkflowFeatures flags,String id,UUID key){
        var api=new SurveyAppointments(db,session,service,flags);
        var now=java.time.OffsetDateTime.now().withNano(0);
        var first=new SurveyAppointments.Slot(now.plusDays(2),now.plusDays(2).plusHours(1));
        var second=new SurveyAppointments.Slot(now.plusDays(3),now.plusDays(3).plusHours(1));
        assertEquals(key,api.calendar(id).getData().caseId());
        var offer=new SurveyAppointments.Input(UUID.randomUUID(),key,6,SurveyAppointments.Op.PROPOSE,null,null,
            List.of(first,second),now.plusHours(4),"Reception","Gate A","Call ahead",null);
        api.change(id,offer);
        api.change(id,offer);
        assertEquals(2,api.calendar(id).getData().busy().size());
        var accept=new SurveyAppointments.Input(UUID.randomUUID(),key,7,SurveyAppointments.Op.CONFIRM,offer.operation(),2,
            null,null,null,null,null,null);
        assertThrows(ApiException.class,()->api.change(id,accept));
        session.use("p502-manager",RoleCode.MANAGER);
        assertThrows(ApiException.class,()->api.calendar(id));
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertTrue(api.calendar(id).getData().busy().isEmpty());
        assertThrows(ApiException.class,api::policy);
        db.execute("SAVEPOINT expiry");
        db.update("update order_survey_appointments set expires_at=now()-interval '1 hour' where id=?",offer.operation());
        assertThrows(ApiException.class,()->api.change(id,accept));
        api.expireOffers();
        api.expireOffers();
        assertNull(api.calendar(id).getData().appointment());
        assertEquals("EXPIRED",api.calendar(id).getData().history().getFirst().get("outcome"));
        db.execute("ROLLBACK TO SAVEPOINT expiry");
        db.execute("SAVEPOINT confirm_online");
        api.change(id,accept);
        api.change(id,accept);
        assertEquals(1,db.queryForObject("select count(*) from user_schedules where reference_id=?",Integer.class,offer.operation().toString()));
        assertEquals(Stage.SURVEY,service.describe(id).orElseThrow().stage());
        db.execute("ROLLBACK TO SAVEPOINT confirm_online");
        var counter=new SurveyAppointments.Input(UUID.randomUUID(),key,7,SurveyAppointments.Op.COUNTER,offer.operation(),null,
            List.of(first),now.plusHours(2),"Customer","Gate B","Call ahead",null);
        api.change(id,counter);
        session.use("second",RoleCode.MANAGER);
        assertEquals(1,api.calendar(id).getData().busy().size());
        db.execute("SAVEPOINT offline");
        var offline=new SurveyAppointments.Input(UUID.randomUUID(),key,8,SurveyAppointments.Op.OFFLINE,counter.operation(),null,
            List.of(first),null,"Reception","Gate A","","Phone agreement");
        api.change(id,offline);
        assertEquals("CONFIRMED",api.calendar(id).getData().appointment().get("status"));
        db.execute("ROLLBACK TO SAVEPOINT offline");
        var confirm=new SurveyAppointments.Input(UUID.randomUUID(),key,8,SurveyAppointments.Op.CONFIRM,counter.operation(),1,
            null,null,null,null,null,null);
        db.execute("SAVEPOINT travel");
        db.update("""
            insert into user_schedules(id,version,created_at,staff_id,start_time,end_time,schedule_type,status)
            values('synthetic-busy',0,now(),'second',?,?,'OTHER','SCHEDULED')
            """,first.end().plusMinutes(10),first.end().plusHours(1));
        assertThrows(ApiException.class,()->api.change(id,confirm));
        db.execute("ROLLBACK TO SAVEPOINT travel");
        api.change(id,confirm);
        assertEquals("HARD",api.calendar(id).getData().busy().getFirst().get("kind"));
        visitChanges(db,api,session,id,key,counter.operation(),second,service,flags);
        System.out.println("Appointment proposal, counter, authority, travel buffer, online/offline confirmation and replay OK");
    }

    static SurveyAppointments.Input incident(UUID key,long version,String op,UUID appointment,List<UUID> completed){
        return new SurveyAppointments.Input(UUID.randomUUID(),key,version,SurveyAppointments.Op.valueOf(op),
            appointment,null,null,null,null,null,null,null,"site update",completed);
    }

    static void visitChanges(JdbcTemplate db,SurveyAppointments api,Session session,String id,UUID key,UUID original,SurveyAppointments.Slot next,OrderWorkflowService service,WorkflowFeatures flags){
        var now=java.time.OffsetDateTime.now().withNano(0);
        db.execute("SAVEPOINT visit");
        db.update("""
            insert into order_workflow_outbox(event_id,recipient_id,recipient_role,channel,milestone)
            select e.id,'p504-customer','CUSTOMER','IN_APP','REMINDER_1H'
            from order_workflow_events e join order_workflow_audit a on a.event_id=e.id
            where e.order_id=? and a.request_id=? and e.event_type='APPOINTMENT_CONFIRM'
            """,id,original);
        session.use("p504-customer",RoleCode.CUSTOMER);
        var move=new SurveyAppointments.Input(UUID.randomUUID(),key,9,SurveyAppointments.Op.RESCHEDULE,original,null,
                List.of(next),now.plusHours(1),"Reception","Gate C","Call ahead",null,"new access time",null);
        api.change(id,move);
        assertEquals(original,api.calendar(id).getData().booking().id());
        assertEquals(1,api.calendar(id).getData().slots().size());
        var accept=new SurveyAppointments.Input(UUID.randomUUID(),key,10,SurveyAppointments.Op.CONFIRM,move.operation(),1,
                null,null,null,null,null,null);
        assertThrows(ApiException.class,()->api.change(id,accept));
        db.execute("SAVEPOINT pending_move");
        api.change(id,incident(key,10,"WITHDRAW",move.operation(),null));
        assertEquals(original,api.calendar(id).getData().booking().id());
        assertEquals(1,db.queryForObject("select count(*) from order_workflow_outbox where milestone='REMINDER_1H' and state='PENDING'",Integer.class));
        db.execute("ROLLBACK TO SAVEPOINT pending_move");
        session.use("second",RoleCode.MANAGER);
        api.change(id,incident(key,10,"DECLINE",move.operation(),null));
        assertEquals(original,api.calendar(id).getData().booking().id());
        db.execute("ROLLBACK TO SAVEPOINT pending_move");
        db.update("update order_survey_appointments set expires_at=now()-interval '1 hour' where id=?",move.operation());
        api.expireOffers();
        assertEquals(original,api.calendar(id).getData().booking().id());
        db.execute("ROLLBACK TO SAVEPOINT pending_move");
        api.change(id,accept);
        api.change(id,accept);
        assertEquals(move.operation(),api.calendar(id).getData().booking().id());
        assertEquals(1,db.queryForObject("select count(*) from order_workflow_outbox where milestone='REMINDER_1H' and state='CANCELLED'",Integer.class));
        assertEquals("CANCELLED",db.queryForObject("select status from user_schedules where reference_id=?",String.class,original.toString()));
        assertEquals(1,api.calendar(id).getData().busy().size());
        db.update("""
            insert into user_schedules(id,version,created_at,staff_id,start_time,end_time,schedule_type,reference_id,status)
            values('protected-mission',0,now(),'second',?,?,'MISSION','other-mission','SCHEDULED')
            """,now.plusDays(6),now.plusDays(6).plusHours(1));
        var cancel=incident(key,11,"CANCEL",move.operation(),null);
        assertThrows(ApiException.class,()->api.change(id,incident(key,11,"CANCEL",UUID.randomUUID(),null)));
        db.execute("SAVEPOINT wrong_reference");
        db.update("update user_schedules set reference_id='other-order' where reference_id=?",move.operation().toString());
        assertThrows(ApiException.class,()->api.change(id,cancel));
        assertEquals("SCHEDULED",db.queryForObject("select status from user_schedules where reference_id='other-order'",String.class));
        db.execute("ROLLBACK TO SAVEPOINT wrong_reference");
        api.change(id,cancel);
        api.change(id,cancel);
        assertNull(api.calendar(id).getData().booking());
        assertEquals(1,db.queryForObject("""
            select count(*) from order_workflow_outbox q join order_workflow_events e on q.event_id=e.id
            where e.order_id=? and e.event_type='APPOINTMENT_CANCEL'
            """,Integer.class,id));
        assertEquals("SURVEY",db.queryForObject("select stage from order_workflows where order_id=?",String.class,id));
        assertEquals("SCHEDULED",db.queryForObject("select status from user_schedules where id='protected-mission'",String.class));
        db.execute("ROLLBACK TO SAVEPOINT visit");
        assertThrows(ApiException.class,()->api.change(id,incident(key,9,"NO_SHOW",original,null)));
        api.change(id,incident(key,9,"DEPART",original,null));
        assertNotNull(api.calendar(id).getData().booking().departed());
        db.execute("savepoint stop_order");
        db.update("""
            insert into user_schedules(id,version,created_at,staff_id,start_time,end_time,schedule_type,reference_id,status)
            values('protected-mission',0,now(),'second',?,?,'MISSION','other-mission','SCHEDULED')
            """,now.plusDays(6),now.plusDays(6).plusHours(1));
        var closure=new OrderClosure(db,session,service,flags,null);
        session.use("p504-customer",RoleCode.CUSTOMER);
        var active=closure.page(id).getData();
        var stop=new OrderClosure.End(active.version(),active.scope(),"Stop requested","",UUID.randomUUID(),true);
        assertFalse(closure.close(id,stop).getData().finished());
        assertEquals("SCHEDULED",db.queryForObject("select status from user_schedules where reference_id=?",String.class,original.toString()));
        session.use("second",RoleCode.MANAGER);
        var coordinated=closure.close(id,new OrderClosure.End(active.version(),active.scope(),"Safe to stop","",UUID.randomUUID(),true)).getData();
        assertTrue(coordinated.coordinated());
        assertFalse(coordinated.finished());
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertTrue(closure.close(id,stop).getData().finished());
        assertThrows(ApiException.class,()->closure.close(id,stop));
        assertEquals("SCHEDULED",db.queryForObject("select status from user_schedules where id='protected-mission'",String.class));
        db.execute("rollback to savepoint stop_order");
        session.use("second",RoleCode.MANAGER);
        System.out.println("Customer stop coordination, terminal lock and unrelated mission isolation OK");
        api.change(id,incident(key,10,"INACCESSIBLE",original,null));
        assertEquals("INACCESSIBLE",api.calendar(id).getData().history().getFirst().get("outcome"));
        db.execute("ROLLBACK TO SAVEPOINT visit");
        db.update("update order_survey_slots set starts_at=?, ends_at=? where appointment_id=? and chosen",now.minusMinutes(15),now.plusMinutes(30),original);
        db.update("update user_schedules set start_time=?,end_time=? where reference_id=?",now.minusMinutes(15),now.plusMinutes(30),original.toString());
        db.execute("SAVEPOINT onsite");
        api.change(id,incident(key,9,"NO_SHOW",original,null));
        assertNull(api.calendar(id).getData().booking());
        db.execute("ROLLBACK TO SAVEPOINT onsite");
        api.change(id,incident(key,9,"START",original,null));
        db.execute("SAVEPOINT reports");
        surveyReports(db,session,id,key,service,flags);
        db.execute("ROLLBACK TO SAVEPOINT reports");
        var done=(UUID)api.calendar(id).getData().targets().getFirst().get("application_id");
        assertThrows(ApiException.class,()->api.change(id,incident(key,10,"PARTIAL",original,List.of(UUID.randomUUID()))));
        api.change(id,incident(key,10,"PARTIAL",original,List.of(done)));
        assertEquals("COMPLETED",db.queryForObject("select status from user_schedules where reference_id=?",String.class,original.toString()));
        var follow=new SurveyAppointments.Input(UUID.randomUUID(),key,11,SurveyAppointments.Op.PROPOSE,null,null,
            List.of(next),now.plusHours(1),"Reception","Gate D","Call ahead",null);
        api.change(id,follow);
        assertEquals(1,api.calendar(id).getData().targets().stream().filter(t->t.get("completed_on")!=null).count());
        assertEquals(original,db.queryForObject("select previous_id from order_survey_appointments where id=?",UUID.class,follow.operation()));
        db.execute("ROLLBACK TO SAVEPOINT visit");
        System.out.println("Reschedule, withdrawal, expiry, cancellation isolation, travel, no-show, partial and follow-up OK");
    }

    static void scheduledStages(JdbcTemplate db,Session session,OrderWorkflowService service,WorkflowFeatures flags,String id){
        db.execute("""
            insert into roles(is_active,is_system_role,created_at,updated_at,role_id,code,name)
            select true,false,now(),now(),gen_random_uuid(),code,code from (values('ADMIN'),('MANAGER')) t(code)
            on conflict(code) do nothing;
            insert into users(email_verified,is_active,created_at,version,role_id,full_name,email,id)
            select true,true,now(),0,role_id,'Automatic clock',lower(code)||'-sla@example.invalid','sla-'||code
            from roles where code in ('ADMIN','MANAGER')
            """);
        var timers=new WorkflowDeadlines(db,service,session,flags);
        session.use("sla-ADMIN",RoleCode.ADMIN);
        var config=timers.settings().getData();
        var calendar=timers.configure(new WorkCalendar(config.revision(),true,config.weekdays(),480,1020,config.holidays(),
            java.util.Map.of(Stage.SUBMITTED,60,Stage.INITIAL_REVIEW,120))).getData();
        session.use("p504-customer",RoleCode.CUSTOMER);
        service.initialize(id,null,UUID.randomUUID());
        var first=timers.get(id).getData();
        assertEquals(60,first.scheduledMinutes().intValue());
        assertEquals(calendar.revision(),first.calendarRevision().longValue());
        assertEquals(first.due(),service.describe(id).orElseThrow().dueAt());
        assertTrue(first.seconds()>=3595&&first.seconds()<=3600);
        session.use("sla-ADMIN",RoleCode.ADMIN);
        db.update("""
            insert into order_deadline_events(order_id,workflow_version,revision,actor_id,action,due_at,remaining_seconds,
              pending,reason,calendar_revision) values(?,0,1,'sla-ADMIN','RESUME',now()-interval '2 minutes',0,false,'Fixture',?)
            """,id,calendar.revision());
        timers.remind();
        timers.remind();
        assertEquals(1,db.queryForObject("select count(*) from order_stage_escalations where order_id=?",Integer.class,id));
        assertEquals(1,timers.alerts("ESCALATED",0).getData().size());
        var extension=timers.apply(id,new WorkflowDeadlines.Input(0,1,WorkflowDeadlines.Op.EXTEND,null,"Delay",calendar.revision(),30)).getData();
        assertEquals(extension.due(),service.describe(id).orElseThrow().dueAt());
        assertTrue(timers.alerts("ESCALATED",0).getData().isEmpty());
        session.use("sla-MANAGER",RoleCode.MANAGER);
        var operation=UUID.randomUUID();
        var claim=new Command(id,0,0,CLAIM,null,null,null,null);
        var receipt=service.advance(operation,claim,null,(s,c)->{});
        assertEquals(receipt,service.advance(operation,claim,null,(s,c)->fail("Schedule replay")));
        var second=timers.get(id).getData();
        assertEquals(120,second.scheduledMinutes().intValue());
        assertEquals(receipt.dueAt(),second.due());
        assertTrue(timers.alerts("ESCALATED",0).getData().isEmpty());
        timers.apply(id,new WorkflowDeadlines.Input(1,0,WorkflowDeadlines.Op.HOLD,java.time.Instant.now().plusSeconds(3600),"Weather"));
        db.update("update order_workflows set workflow_version=workflow_version+1 where order_id=?",id);
        var held=timers.get(id).getData();
        assertNotNull(held.review());
        assertEquals(1,held.revision());
        db.update("update orders set version=version+1 where id=?",id);
        timers.apply(id,new WorkflowDeadlines.Input(2,1,WorkflowDeadlines.Op.RESUME,null,"Cleared"));
        assertEquals(2,db.queryForObject("select count(*) from order_stage_clocks where order_id=?",Integer.class,id));
        System.out.println("Stage SLA submission, escalation dedup, extension, claim replay and same-stage hold OK");
    }

    static void offers(JdbcTemplate db,Session session,String id,OrderWorkflowService service,WorkflowFeatures flags,
                       ManagerProposalDrafts plans,UUID scope){
        db.execute("savepoint offers");
        var api=new ScopeOffers(db,session,service,flags,plans);
        var deadline=java.time.Instant.now().plusSeconds(3600);
        db.execute("savepoint original_scope");
        var originalOffer=api.publish(id,new ScopeOffers.Publish(scope,null,0,deadline,true)).getData();
        assertEquals("original",originalOffer.changes().getFirst().field());
        assertEquals("OPEN",originalOffer.status());
        db.execute("rollback to savepoint original_scope");
        var lines=plans.read(id,scope).getData().fields().stream().filter(f->f.key().equals("address")||f.key().startsWith("name/"))
            .map(f->new ManagerProposalDrafts.Edit(f.key(),"Change "+f.label(),"Survey",ManagerProposalDrafts.Impact.MATERIAL)).toList();
        var d=plans.save(id,new ManagerProposalDrafts.Write(scope,null,0,new ManagerProposalDrafts.Body("Internal only",lines))).getData().draft();
        var post=new ScopeOffers.Publish(scope,d.id(),d.version(),deadline);
        var first=api.publish(id,post).getData();
        var timers=new WorkflowDeadlines(db,service,session,flags);
        var clock=timers.get(id).getData();
        assertEquals("CUSTOMER",clock.responsible());
        timers.remind();
        timers.remind();
        assertEquals(1,db.queryForObject("""
            select count(*) from order_workflow_outbox q join order_workflow_events e on e.id=q.event_id
            where e.order_id=? and q.milestone like 'SLA:%'
            """,Integer.class,id));
        session.use("p504-customer",RoleCode.CUSTOMER);
        var ask=new WorkflowDeadlines.Input(clock.workflow(),0,WorkflowDeadlines.Op.REQUEST,null,"More time");
        assertTrue(timers.apply(id,ask).getData().pending());
        assertEquals("MANAGER",timers.get(id).getData().responsible());
        assertThrows(ApiException.class,()->timers.apply(id,ask));
        session.use("second",RoleCode.MANAGER);
        var ext=timers.apply(id,new WorkflowDeadlines.Input(clock.workflow(),1,WorkflowDeadlines.Op.EXTEND,deadline.plusSeconds(600),"Approved")).getData();
        assertEquals(ext.due(),api.page(id,null).getData().due());
        assertEquals(ext.due(),service.describe(id).orElseThrow().dueAt());
        db.execute("savepoint work_calendar");
        assertThrows(ApiException.class,()->timers.settings());
        db.execute("""
            insert into roles(is_active,is_system_role,created_at,updated_at,role_id,code,name)
            values(true,false,now(),now(),gen_random_uuid(),'ADMIN','Admin') on conflict(code) do nothing;
            insert into users(email_verified,is_active,created_at,version,role_id,full_name,email,id)
            select true,true,now(),0,role_id,'Calendar admin','calendar-admin@example.invalid','calendar-admin'
            from roles where code='ADMIN'
            """);
        db.execute("savepoint signed_test");
        try { signedTest(db,session,id,service,flags,api,first); }
        catch(Exception ex){throw new AssertionError(ex);}
        db.execute("rollback to savepoint signed_test");
        session.use("calendar-admin",RoleCode.ADMIN);
        db.execute("savepoint lifecycle");
        var lifecycle=new OrderLifecycle(db,flags,service,session);
        var policy=new OrderLifecycle.Policy(true,true,7);
        var approval=new OrderLifecycle.Approval(policy,lifecycle.preview(policy).getData().token(),"Isolated test");
        assertEquals(1,lifecycle.approve(approval).getData().revision());
        assertThrows(ApiException.class,()->lifecycle.approve(approval));
        db.update("""
            insert into order_deadline_events(order_id,workflow_version,revision,actor_id,action,due_at,remaining_seconds,pending,reason)
            select order_id,workflow_version,999,'second','EXTEND',now()-interval '30 days',0,false,'test' from order_workflows where order_id=?
            """,id);
        timers.remind();
        lifecycle.expire();
        assertEquals(Stage.WAITING_CUSTOMER_RESPONSE,service.describe(id).orElseThrow().stage());
        db.update("""
            update order_workflow_outbox set state='DELIVERED',delivered_at=now()-interval '20 days'
            where event_id=(select id from order_workflow_events where order_id=? order by sequence_no desc limit 1)
            """,id);
        db.update("""
            insert into order_delivery_reads(delivery_id,recipient_id,read_at)
            select q.id,q.recipient_id,now()-interval '15 days' from order_workflow_outbox q
            join order_workflow_events e on e.id=q.event_id where e.order_id=? and q.milestone='SLA:999:OVERDUE'
            """,id);
        assertEquals(1,lifecycle.preview(policy).getData().orders());
        lifecycle.expire();
        assertEquals(Stage.WAITING_CUSTOMER_RESPONSE,service.describe(id).orElseThrow().stage());
        db.execute("""
            insert into order_lifecycle_policies(revision,actor_id,effective_at,retention,auto_closure,grace_days,reason)
            values(2,'calendar-admin',now()-interval '40 days',true,true,7,'Historical test')
            """);
        lifecycle.expire();
        lifecycle.expire();
        assertEquals(Stage.FINISHED,service.describe(id).orElseThrow().stage());
        assertEquals(1,db.queryForObject("select count(*) from order_lifecycle_audit where action='TIMEOUT' and target=?",Integer.class,id));
        db.execute("rollback to savepoint lifecycle");
        System.out.println("Lifecycle preview, stale policy, notification guard, grace period and single closure OK");
        db.execute("savepoint broken_request");
        assertTrue(timers.alerts("MISSING_REQUEST",0).getData().stream().noneMatch(row->id.equals(row.get("order_id"))));
        db.update("update order_workflows set request_id=gen_random_uuid(),workflow_version=workflow_version+1 where order_id=?",id);
        db.update("update users set is_active=false where id='second'");
        for(var fault:List.of("MISSING_REQUEST","INACTIVE_MANAGER","WORKFLOW_MISMATCH")){
            assertTrue(timers.alerts(fault,0).getData().stream().anyMatch(row->id.equals(row.get("order_id"))
                && Boolean.TRUE.equals(row.get("internal"))&&fault.equals(row.get("milestone"))));
        }
        db.update("update users set is_active=true where id='second'");
        session.use("second",RoleCode.MANAGER);
        assertTrue(timers.alerts(null,0).getData().stream().noneMatch(row->Boolean.TRUE.equals(row.get("internal"))));
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertThrows(ApiException.class,()->timers.alerts(null,0));
        db.execute("rollback to savepoint broken_request");
        session.use("calendar-admin",RoleCode.ADMIN);
        var initial=timers.settings().getData();
        var config=new WorkCalendar(initial.revision(),true,new java.util.TreeSet<>(List.of(1,2,3,4,5)),480,1020,
            new java.util.TreeSet<>(List.of(java.time.LocalDate.parse("2026-12-21"))));
        var calendar=timers.configure(config).getData();
        assertEquals(config.holidays(),calendar.holidays());
        assertThrows(ApiException.class,()->timers.configure(config));
        session.use("second",RoleCode.MANAGER);
        assertThrows(ApiException.class,()->timers.configure(config));
        var work=new WorkflowDeadlines.Input(clock.workflow(),2,WorkflowDeadlines.Op.EXTEND,null,"One hour",calendar.revision(),60);
        assertThrows(ApiException.class,()->timers.apply(id,new WorkflowDeadlines.Input(clock.workflow(),2,
            WorkflowDeadlines.Op.EXTEND,null,"Stale",initial.revision(),60)));
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertThrows(ApiException.class,()->timers.apply(id,work));
        assertNull(timers.get(id).getData().availableCalendar());
        session.use("second",RoleCode.MANAGER);
        var extended=timers.apply(id,work).getData();
        assertEquals(calendar.revision(),extended.calendarRevision().longValue());
        assertEquals(extended.due(),api.page(id,null).getData().due());
        assertTrue(extended.seconds()>=3598);
        var hold=timers.apply(id,new WorkflowDeadlines.Input(clock.workflow(),3,WorkflowDeadlines.Op.HOLD,deadline,"Rain")).getData();
        assertEquals("MANAGER",hold.responsible());
        session.use("calendar-admin",RoleCode.ADMIN);
        timers.configure(new WorkCalendar(calendar.revision(),false,config.weekdays(),540,900,config.holidays()));
        session.use("second",RoleCode.MANAGER);
        var resumed=timers.apply(id,new WorkflowDeadlines.Input(clock.workflow(),4,WorkflowDeadlines.Op.RESUME,null,"Clear")).getData();
        assertEquals(calendar,resumed.availableCalendar());
        assertTrue(Math.abs(resumed.seconds()-hold.seconds())<=3);
        db.execute("rollback to savepoint work_calendar");
        System.out.println("Working calendar authorization, stale revision, frozen hold/resume and customer deadline OK");
        timers.apply(id,new WorkflowDeadlines.Input(clock.workflow(),2,WorkflowDeadlines.Op.HOLD,deadline,"Weather"));
        assertFalse(api.page(id,null).getData().live());
        timers.apply(id,new WorkflowDeadlines.Input(clock.workflow(),3,WorkflowDeadlines.Op.RESUME,null,"Cleared"));
        assertTrue(api.page(id,null).getData().live());
        System.out.println("Reminder deduplication, extension, hold, resume and stale command OK");
        assertEquals(2,first.changes().size());
        assertFalse(first.toString().contains("Internal only"));
        api.close(id,new ScopeOffers.Close(first.id(),0,first.fingerprint(),false,"Update"));
        var v2=api.publish(id,post).getData();
        assertEquals(2,v2.number());
        assertNull(v2.lastRespondedId());
        assertNull(v2.lastConfirmedId());
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertFalse(api.page(id,first.id()).getData().live());
        try{
            var archived=api.proposal(id,first.id());
            assertEquals("no-store",archived.getHeaders().getCacheControl());
            try(var document=org.apache.pdfbox.Loader.loadPDF(archived.getBody())){
                var text=new org.apache.pdfbox.text.PDFTextStripper().getText(document);
                assertTrue(text.contains("ĐỀ XUẤT PHẠM VI"));
                assertTrue(text.contains(first.fingerprint()));
                assertFalse(text.contains(v2.fingerprint()));
                assertFalse(text.contains("Internal only"));
                assertFalse(text.contains("XÁC NHẬN PHẠM VI"));
            }
        }catch(java.io.IOException ex){throw new AssertionError(ex);}
        assertThrows(ApiException.class,()->api.proposal(id,UUID.randomUUID()));
        assertThrows(ApiException.class,()->api.confirmation(id,first.id()));
        var accept=new ScopeOffers.Vote(lines.getFirst().field(),ScopeOffers.Decision.ACCEPT,"");
        assertEquals("address",accept.field());
        var childField=lines.getLast().field();
        assertEquals(List.of("address"),v2.dependencies().get(childField).parents());
        for(String scenario:List.of("CHILD_EDIT","PARENT_EDIT","PARENT_OBJECTION")){
            db.execute("savepoint dependency_test");
            boolean independent=scenario.equals("CHILD_EDIT");
            String keep=independent?"address":childField;
            String dispute=independent?childField:"address";
            api.reply(id,new ScopeOffers.Reply(v2.id(),0,List.of(
                new ScopeOffers.Vote(keep,ScopeOffers.Decision.ACCEPT,"Checked"),
                new ScopeOffers.Vote(dispute,ScopeOffers.Decision.CHANGE,"Revise")),true));
            session.use("second",RoleCode.MANAGER);
            var updated=lines.stream().map(x->x.field().equals(dispute)&&!scenario.equals("PARENT_OBJECTION")?
                new ManagerProposalDrafts.Edit(x.field(),"Revised value","Survey",x.impact()):x).toList();
            var nextDraft=plans.save(id,new ManagerProposalDrafts.Write(scope,d.id(),d.version(),
                new ManagerProposalDrafts.Body("Private",updated))).getData().draft();
            var revised=api.publish(id,new ScopeOffers.Publish(scope,d.id(),nextDraft.version(),deadline,false,v2.id(),
                List.of(new ScopeOffers.Answer(dispute,"Reviewed")))).getData();
            assertTrue(revised.reusable().isEmpty());
            session.use("p504-customer",RoleCode.CUSTOMER);
            var prior=new ScopeOffers.Vote(keep,ScopeOffers.Decision.ACCEPT,"Checked",v2.id());
            assertEquals(independent?List.of(prior):List.of(),api.page(id,null).getData().reusable());
            var reuse=new ScopeOffers.Reply(revised.id(),0,List.of(prior),true);
            if(independent){
                assertEquals("OPEN",api.reply(id,reuse).getData().status());
                assertThrows(ApiException.class,()->api.close(id,new ScopeOffers.Close(revised.id(),1,revised.fingerprint(),true,null)));
            }else assertThrows(ApiException.class,()->api.reply(id,reuse));
            db.execute("rollback to savepoint dependency_test");
        }
        System.out.println("Offer field dependencies, changed child, parent veto, invalid reuse and partial consent OK");
        assertThrows(ApiException.class,()->api.reply(id,new ScopeOffers.Reply(first.id(),0,List.of(accept),true)));
        api.reply(id,new ScopeOffers.Reply(v2.id(),0,List.of(accept),false));
        session.use("second",RoleCode.MANAGER);
        assertTrue(api.page(id,null).getData().drafts().isEmpty());
        session.use("p504-customer",RoleCode.CUSTOMER);
        api.reply(id,new ScopeOffers.Reply(v2.id(),1,List.of(accept),true));
        assertThrows(ApiException.class,()->api.close(id,new ScopeOffers.Close(v2.id(),2,v2.fingerprint(),true,null)));
        api.reply(id,new ScopeOffers.Reply(v2.id(),2,List.of(new ScopeOffers.Vote(lines.getLast().field(),ScopeOffers.Decision.CHANGE,"Fix")),true));
        session.use("second",RoleCode.MANAGER);
        boolean positive="on".equals(db.queryForObject("select current_setting('odms.quote_fixture',true)",String.class));
        if(positive){
            var review=new ManagerChecklistReview(db,session);
            var targets=review.get(id,scope).getData().targets();
            assertEquals(1,targets.size());
            review.save(id,scope,new ManagerChecklistReview.Command(UUID.randomUUID(),0L,List.of(targets.getFirst().key()),
                ManagerChecklistReview.Action.ACCEPT,"Checked","",List.of(),null));
        }
        assertThrows(ApiException.class,()->api.publish(id,post));
        var answer=new ScopeOffers.Answer(lines.getLast().field(),"Survey reconfirmed");
        assertThrows(ApiException.class,()->api.publish(id,new ScopeOffers.Publish(scope,d.id(),d.version(),deadline,false,v2.id(),List.of())));
        assertThrows(ApiException.class,()->api.publish(id,new ScopeOffers.Publish(scope,d.id(),d.version(),deadline,false,first.id(),List.of(answer))));
        var v3=api.publish(id,new ScopeOffers.Publish(scope,d.id(),d.version(),deadline,false,v2.id(),List.of(answer))).getData();
        assertEquals("Fix",v3.explanations().getFirst().note());
        assertEquals(answer.text(),v3.explanations().getFirst().text());
        assertEquals(v2.id(),v3.previousId());
        assertEquals(v2.id(),v3.lastRespondedId());
        assertNull(v3.lastConfirmedId());
        assertNull(api.page(id,first.id()).getData().lastRespondedId());
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertTrue(v3.reusable().isEmpty());
        var choices=api.page(id,null).getData().reusable();
        var inherited=new ScopeOffers.Vote(accept.field(),ScopeOffers.Decision.ACCEPT,"",v2.id());
        assertEquals(positive?List.of():List.of(inherited),choices);
        var fake=new ScopeOffers.Vote(accept.field(),ScopeOffers.Decision.ACCEPT,"",first.id());
        assertThrows(ApiException.class,()->api.reply(id,new ScopeOffers.Reply(v3.id(),0,List.of(fake),true)));
        assertThrows(ApiException.class,()->api.reply(id,new ScopeOffers.Reply(v3.id(),0,List.of(inherited),false)));
        if(positive)assertThrows(ApiException.class,()->api.reply(id,new ScopeOffers.Reply(v3.id(),0,List.of(inherited),true)));
        var votes=lines.stream().map(x->!positive&&x.field().equals(accept.field())?inherited:
            new ScopeOffers.Vote(x.field(),ScopeOffers.Decision.ACCEPT,"")).toList();
        var answered=api.reply(id,new ScopeOffers.Reply(v3.id(),0,votes,true)).getData();
        assertEquals("OPEN",answered.status());
        assertTrue(answered.reusable().isEmpty());
        assertEquals(positive?0:1,db.queryForObject("""
            select count(*) from order_scope_offer_replies where offer_id=? and source_offer=? and source_version=2
            """,Integer.class,v3.id(),v2.id()));
        var confirm=new ScopeOffers.Close(v3.id(),1,v3.fingerprint(),true,null);
        assertEquals("CONFIRMED",api.close(id,confirm).getData().status());
        assertEquals("CONFIRMED",api.close(id,confirm).getData().status());
        assertEquals(1,db.queryForObject("select count(*) from order_scope_confirmations where offer_id=?",Integer.class,v3.id()));
        assertThrows(ApiException.class,()->api.confirmation(id,v2.id()));
        try{
            var file=api.confirmation(id,v3.id());
            assertEquals("no-store",file.getHeaders().getCacheControl());
            try(var pdf=org.apache.pdfbox.Loader.loadPDF(file.getBody())){
                var content=new org.apache.pdfbox.text.PDFTextStripper().getText(pdf);
                assertTrue(content.contains("XÁC NHẬN PHẠM VI"));
                assertTrue(content.contains(v3.fingerprint()));
                assertTrue(content.contains(answer.text()));
                assertTrue(content.contains("Fix"));
                assertFalse(content.contains("Internal only"));
            }
        }catch(java.io.IOException ex){throw new AssertionError(ex);}
        System.out.println("Confirmed PDF, Vietnamese content, private notes and cache policy OK");
        var gate=new QuoteReadiness(db,session,service,flags,Optional.of(
            new com.ondemandmonitoring.order.draft.ManagerChecklistReview(db,session)));
        assertEquals(ErrorCode.ACCESS_DENIED,assertThrows(ApiException.class,()->gate.preview(id)).getErrorCode());
        session.use("second",RoleCode.MANAGER);
        var frozen=new ManagerChecklistReview(db,session);
        assertFalse(frozen.get(id,scope).getData().editable());
        session.use("p502-manager",RoleCode.MANAGER);
        assertThrows(ApiException.class,()->frozen.get(id,scope));
        session.use("second",RoleCode.MANAGER);
        var preview=gate.preview(id).getData();
        assertTrue(preview.blocked().contains(positive?"INTEGRITY":"WORK"));
        assertNull(preview.token());
        assertThrows(ApiException.class,()->gate.complete(id,new QuoteReadiness.Confirm(UUID.randomUUID(),"stale",true)));
        assertThrows(ApiException.class,()->gate.handoff(id,UUID.randomUUID()));
        assertEquals(0,db.queryForObject("select count(*) from order_quote_receipts where order_id=?",Integer.class,id));
        System.out.println("Quote readiness excludes incomplete submissions, customer access and stale receipts OK");
        if(positive){
            verifyReceipt(db,gate,id,scope);
            var v4=api.publish(id,post).getData();
            assertEquals(v3.id(),v4.lastConfirmedId());
            api.close(id,new ScopeOffers.Close(v4.id(),0,v4.fingerprint(),false,"Reissue"));
            var v5=api.publish(id,post).getData();
            assertEquals(v4.id(),v5.previousId());
            assertEquals(v3.id(),v5.lastConfirmedId());
            assertEquals(v3.id(),v5.lastRespondedId());
            session.use("p504-customer",RoleCode.CUSTOMER);
            assertTrue(api.page(id,null).getData().reusable().isEmpty());
            assertFalse(api.page(id,v3.id()).getData().live());
            System.out.println("Historical anchors survive reopening and withdrawal without restoring consent OK");
        }
        db.execute("rollback to savepoint offers");
        session.use("second",RoleCode.MANAGER);
        System.out.println("Offer withdrawal, privacy, prior versions, partial decisions, revision, confirmation replay OK");
    }
    static void verifyReceipt(JdbcTemplate db,QuoteReadiness gate,String id,UUID scope){
        var draft=db.queryForObject("select draft_id from order_checklist_revisions where scope_revision_id=?",UUID.class,scope);
        var round=UUID.randomUUID();
        var item=UUID.randomUUID();
        db.update("insert into order_file_rounds(id,kind,draft_id) values(?,'DRAFT',?)",round,draft);
        db.update("insert into order_file_items values(?,?,false)",round,item);
        db.update("""
            insert into order_preflight(draft_id,draft_version,round_id,item_id,policy,confirmed_at,confirmation_hash)
            values(?,1,?,?,'{}',now(),repeat('a',64))
            """,draft,round,item);
        db.update("insert into order_submission_sources values(?,?)",draft,id);
        db.update("""
            insert into order_submission_receipts(draft_id,draft_version,order_id,scope_id,checklist_revision,
              actor_id,operation_id,request_hash,snapshot)
            values(?,1,?,?,1,'p504-customer',gen_random_uuid(),repeat('a',64),
              jsonb_build_object('review',jsonb_build_object('confirmation_hash',repeat('a',64))))
            """,draft,id,scope);
        db.update("""
            update orders set site_contact_name='Fixture', site_contact_phone='0900000000',
            preferred_date_from=current_date+2,preferred_date_to=current_date+3 where id=?
            """,id);
        var valid=gate.preview(id).getData();
        sample("readiness",()->assertTrue(gate.preview(id).getData().blocked().isEmpty()));
        assertEquals(java.util.Set.of(),valid.blocked());
        assertEquals(2,valid.images());
        var command=new QuoteReadiness.Confirm(UUID.randomUUID(),valid.token(),true);
        assertEquals(command.operation(),gate.complete(id,command).getData().receipt());
        assertEquals(command.operation(),gate.complete(id,command).getData().receipt());
        assertEquals(2,gate.handoff(id,command.operation()).path("images").asInt());
        var locked=gate.preview(id).getData();
        var reopen=new QuoteReadiness.Reopen(UUID.randomUUID(),locked.orderVersion(),locked.workflowVersion(),
            Stage.SCOPE_PREPARATION,"Recheck evidence");
        assertEquals(Stage.SCOPE_PREPARATION,gate.reopen(id,reopen).getData().stage());
        assertTrue(gate.preview(id).getData().blocked().contains("CONSENT"));
        assertThrows(ApiException.class,()->gate.handoff(id,command.operation()));
        System.out.println("Shared work counted once, receipt replay and invalidation OK");
    }

    static void supplements(JdbcTemplate db,Session session,String id,OrderWorkflowService service,WorkflowFeatures flags){
        db.execute("savepoint supplements");
        var store=new OrderFiles(db,session,null,null,new DataSourceTransactionManager(db.getDataSource()),flags);
        var api=new OrderSupplements(db,session,service,flags,java.util.Optional.of(store));
        var initial=api.page(id).getData();
        var scope=initial.scope();
        var deadline=java.time.Instant.now().plusSeconds(86400);
        var optional=new OrderSupplements.Question("address","Hint",OrderSupplements.Priority.OPTIONAL,OrderSupplements.ResponseType.EXPLANATION);
        var first=new OrderSupplements.Issue(scope,initial.version(),deadline,"",List.of(optional));
        var info=api.issue(id,first).getData();
        assertEquals(initial.version(),info.version());
        assertThrows(ApiException.class,()->api.issue(id,first));
        var field=info.fields().getFirst();
        db.execute("savepoint consultation");
        session.use("p504-customer",RoleCode.CUSTOMER);
        api.action(id,new OrderSupplements.Answer(scope,field.id(),0,OrderSupplements.Act.DRAFT,"private"));
        api.action(id,new OrderSupplements.Answer(scope,field.id(),1,OrderSupplements.Act.HELP,"Please explain"));
        var guidance=new OrderSupplements.Answer(scope,field.id(),2,OrderSupplements.Act.ADVISE,"Instructions");
        assertThrows(ApiException.class,()->api.action(id,guidance));
        session.use("second",RoleCode.MANAGER);
        var advised=api.action(id,guidance).getData().fields().getFirst();
        assertNull(advised.draft());
        assertEquals("OPEN",advised.state());
        assertEquals(2,advised.discussion().size());
        assertThrows(ApiException.class,()->api.action(id,guidance));
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertEquals("private",api.page(id).getData().fields().getFirst().draft());
        session.use("second",RoleCode.MANAGER);
        db.execute("rollback to savepoint consultation");
        api.action(id,new OrderSupplements.Answer(scope,field.id(),0,OrderSupplements.Act.WITHDRAW,"Resolved"));
        var questions=initial.targets().stream().limit(2).map(v->new OrderSupplements.Question(v.key(),"Confirm",
            OrderSupplements.Priority.REQUIRED,OrderSupplements.ResponseType.CORRECTION)).toList();
        var open=api.issue(id,new OrderSupplements.Issue(scope,initial.version(),deadline,"",questions)).getData();
        assertEquals(Stage.WAITING_CUSTOMER_RESPONSE,Stage.valueOf(db.queryForObject("select stage from order_workflows where order_id=?",String.class,id)));
        var a=open.fields().getFirst();
        var b=open.fields().get(1);
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertTrue(api.page(id).getData().targets().isEmpty());
        assertThrows(ApiException.class,()->api.action(id,new OrderSupplements.Answer(scope,field.id(),1,OrderSupplements.Act.SUBMIT,"Late")));
        var save=new OrderSupplements.Answer(scope,a.id(),0,OrderSupplements.Act.DRAFT,"private");
        api.action(id,save);
        assertThrows(ApiException.class,()->api.action(id,save));
        session.use("second",RoleCode.MANAGER);
        assertNull(api.page(id).getData().fields().getFirst().draft());
        session.use("p504-customer",RoleCode.CUSTOMER);
        api.action(id,new OrderSupplements.Answer(scope,a.id(),1,OrderSupplements.Act.SUBMIT,"Answer"));
        assertEquals(Stage.WAITING_CUSTOMER_RESPONSE,Stage.valueOf(db.queryForObject("select stage from order_workflows where order_id=?",String.class,id)));
        session.use("second",RoleCode.MANAGER);
        api.action(id,new OrderSupplements.Answer(scope,b.id(),0,OrderSupplements.Act.WITHDRAW,"Resolved"));
        assertEquals(Stage.SCOPE_PREPARATION,Stage.valueOf(db.queryForObject("select stage from order_workflows where order_id=?",String.class,id)));
        var reviewed=api.action(id,new OrderSupplements.Answer(scope,a.id(),2,OrderSupplements.Act.REVISE,"Detail")).getData();
        api.issue(id,new OrderSupplements.Issue(scope,reviewed.version(),deadline,"",List.of(
            questions.stream().filter(q->q.target().equals(a.target())).findFirst().orElseThrow())));
        session.use("p504-customer",RoleCode.CUSTOMER);
        var last=api.page(id).getData().fields().getFirst();
        assertEquals(3,last.number());
        api.action(id,new OrderSupplements.Answer(scope,last.id(),0,OrderSupplements.Act.SUBMIT,"Final"));
        session.use("second",RoleCode.MANAGER);
        api.action(id,new OrderSupplements.Answer(scope,last.id(),1,OrderSupplements.Act.ACCEPT,"OK"));
        var planApi=new ManagerProposalDrafts(db,session,service,null,java.util.Optional.empty(),
            new com.ondemandmonitoring.order.objectservice.ObjectServiceRepository(db),
            java.util.Optional.of(new com.ondemandmonitoring.order.objectservice.ChecklistPreview(
                new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(db))));
        var adjustment=new ManagerProposalDrafts.Edit(last.target(),"Manager correction","Survey",ManagerProposalDrafts.Impact.MATERIAL);
        var draft=planApi.save(id,new ManagerProposalDrafts.Write(scope,null,0,new ManagerProposalDrafts.Body("",List.of(adjustment)))).getData().draft();
        var diff=planApi.responses(id,scope).getData().getFirst();
        assertTrue(diff.conflict());
        assertEquals("Final",diff.customer());
        var merge=new ManagerProposalDrafts.Merge(scope,draft.id(),draft.version(),last.id(),ManagerProposalDrafts.Decision.CUSTOMER,"Verified",null);
        assertEquals("Final",planApi.merge(id,merge).getData().draft().body().changes().getFirst().value());
        assertThrows(ApiException.class,()->planApi.merge(id,merge));
        assertTrue(planApi.responses(id,scope).getData().isEmpty());
        assertEquals(Stage.SCOPE_PREPARATION,Stage.valueOf(db.queryForObject("select stage from order_workflows where order_id=?",String.class,id)));
        var proof=new OrderSupplements.Question("address","Proof",OrderSupplements.Priority.REQUIRED,OrderSupplements.ResponseType.DOCUMENT);
        var request=api.issue(id,new OrderSupplements.Issue(scope,api.page(id).getData().version(),deadline,"Survey",List.of(proof)));
        var key=request.getData().fields().getFirst().id();
        var slot=new OrderFiles.Slot(key,key);
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertTrue(store.list(slot).isEmpty());
        var attachment=UUID.randomUUID();
        db.update("""
            insert into order_files(id,round_id,uploader_id,filename,mime,size_bytes,sha256,state,expires_at,bucket,object_key)
            values(?,?,'p504-customer','proof.jpg','image/jpeg',100,repeat('f',64),'READY',null,'fake','proof-only')
            """,attachment,key);
        db.update("insert into order_file_links(round_id,item_id,file_id) values(?,?,?)",key,key,attachment);
        api.action(id,new OrderSupplements.Answer(scope,key,0,OrderSupplements.Act.SUBMIT,"Proof"));
        session.use("second",RoleCode.MANAGER);
        assertEquals(1,store.list(slot).size());
        db.execute("rollback to savepoint supplements");
        System.out.println("Field request gates, conflict, privacy, withdrawal, partial response, resubmission OK");
    }
    static void surveyReports(JdbcTemplate db,Session session,String id,UUID key,OrderWorkflowService service,WorkflowFeatures flags){
        var storage=new OrderFiles(db,session,null,null,new DataSourceTransactionManager(db.getDataSource()),flags);
        var api=new SurveyReports(db,session,service,flags,storage);
        var doc=api.open(id,key).getData();
        assertEquals(doc.id(),api.open(id,key).getData().id());
        var page=api.page(id).getData();
        var t=page.targets().getFirst();
        var file=UUID.randomUUID();
        db.update("""
            insert into order_files(id,round_id,uploader_id,filename,mime,size_bytes,sha256,state,expires_at,bucket,object_key)
            values(?,?,'second','survey.jpg','image/jpeg',100,repeat('d',64),'READY',null,'fake','survey-only')
            """,file,doc.id());
        db.update("insert into order_file_links(round_id,item_id,file_id) values(?,?,?)",doc.id(),doc.id(),file);
        var shared=new Finding(UUID.randomUUID(),(UUID)t.get("object_id"),(UUID)t.get("application_id"),null,
            Source.MEASURED,Verdict.FEASIBLE,"wall","survey","12 m",10d,106d,true,false,List.of(file));
        var internal=new Finding(UUID.randomUUID(),null,null,null,Source.OBSERVED,Verdict.FEASIBLE,
            "private observation","private advice",null,null,null,false,false,List.of(file));
        var body=new Body("participants","private","site",Verdict.NOT_FEASIBLE,List.of(shared,internal));
        var save=new Save(doc.id(),0,body);
        assertEquals(1,api.save(id,save).getData().version());
        assertThrows(ApiException.class,()->api.save(id,save));
        var until=java.time.LocalDate.now().plusDays(3);
        var seal=new Seal(doc.id(),1,page.workflowVersion(),until,true,null);
        api.seal(id,seal);
        api.seal(id,seal);
        assertFalse(api.page(id).getData().ready());
        assertEquals(2,db.queryForObject("select count(*) from order_survey_finding_files where report_id=?",Integer.class,doc.id()));
        assertEquals(0,db.queryForObject("select count(*) from order_survey_report_coverage where report_id=?",Integer.class,doc.id()));
        session.use("p504-customer",RoleCode.CUSTOMER);
        var visible=api.published(id).getData().getFirst().body();
        assertNull(visible.attendees());
        assertNull(visible.internal());
        assertEquals(List.of(shared),visible.findings());
        assertThrows(ApiException.class,()->api.open(id,key));
        assertThrows(ApiException.class,()->api.attachment(id,doc.id(),UUID.randomUUID()));
        session.use("second",RoleCode.MANAGER);
        var correction=api.open(id,key).getData();
        var updated=new Body("participants","internal","corrected",Verdict.FEASIBLE,List.of(shared));
        api.save(id,new Save(correction.id(),0,updated));
        api.seal(id,new Seal(correction.id(),1,api.page(id).getData().workflowVersion(),until,false,"correction"));
        var latest=api.page(id).getData();
        assertTrue(latest.ready());
        assertEquals(2,latest.history().size());
        assertEquals(body,latest.history().getLast().body());
        supplements(db,session,id,service,flags);
        var plans=new ManagerProposalDrafts(db,session,service,null,java.util.Optional.empty(),
            new com.ondemandmonitoring.order.objectservice.ObjectServiceRepository(db),
            java.util.Optional.of(new com.ondemandmonitoring.order.objectservice.ChecklistPreview(
                new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(db))));
        var scope=db.queryForObject("select current_id from order_scope_heads where order_id=?",UUID.class,id);
        var before=plans.read(id,scope).getData();
        offers(db,session,id,service,flags,plans,scope);
        var field=before.fields().stream().filter(v->v.key().startsWith("name/")).findFirst().orElseThrow();
        db.execute("savepoint object_plan");
        var applications=db.queryForList("select application_id from order_object_services where revision_id=?",UUID.class,scope);
        var choices=applications.stream().map(a->new ProposalServices.Choice(a,ProposalServices.Decision.REMOVE,null,"survey")).toList();
        var remove=new ManagerProposalDrafts.Write(scope,null,0,new ManagerProposalDrafts.Body("",List.of(),List.of(),List.of(choices.getFirst())));
        var result=plans.servicePreview(id,remove).getData();
        assertEquals(2,result.calculation().before().images());
        assertTrue(result.calculation().proposed().stream().anyMatch(task->task.code().equals("GEN01")));
        var work=result.tasks().stream().filter(task->task.sources().size()==2).findFirst().orElseThrow();
        assertEquals(1,work.remaining());
        assertEquals(2,work.images());
        assertThrows(ApiException.class,()->plans.save(id,new ManagerProposalDrafts.Write(scope,null,0,
            new ManagerProposalDrafts.Body("",List.of(),List.of(),choices))));
        assertNull(plans.read(id,scope).getData().draft().id());
        var reduced=plans.save(id,remove).getData().draft();
        assertEquals(1,db.queryForObject("select count(*) from order_proposal_service_changes where draft_id=?",Integer.class,reduced.id()));
        db.execute("rollback to savepoint object_plan");
        System.out.println("Service batch atomicity and shared task retention OK");
        UUID original=UUID.fromString(field.key().substring(5));
        var split=new ManagerProposalDrafts.Group(UUID.randomUUID(),ManagerProposalDrafts.Kind.SPLIT,List.of(original),
            "Section","OTHER","Access",null,null,null,3,"X");
        var divide=new ManagerProposalDrafts.Write(scope,null,0,new ManagerProposalDrafts.Body("",List.of(),List.of(split)));
        var projection=plans.preview(id,divide).getData();
        var sourceImpact=projection.stream().filter(r->r.field().equals("boundary/"+original)).findFirst().orElseThrow();
        assertEquals(1,sourceImpact.pointsToReview());
        assertEquals(2,sourceImpact.surveyedServices());
        assertTrue(sourceImpact.accessReview());
        assertEquals(3,projection.stream().filter(r->r.source().equals("SPLIT")).count());
        assertTrue(projection.stream().filter(r->r.source().equals("SPLIT")).allMatch(r->r.tasks()==0&&r.points()==0&&r.services()==0));
        assertThrows(ApiException.class,()->plans.save(id,new ManagerProposalDrafts.Write(scope,null,0,
            new ManagerProposalDrafts.Body("",List.of(),List.of(split,split)))));
        var excluded=new ManagerProposalDrafts.Group(UUID.randomUUID(),ManagerProposalDrafts.Kind.EXCLUDE,List.of(original),
            "Excluded",null,"No access",null,null,null,0,null);
        assertThrows(ApiException.class,()->plans.save(id,new ManagerProposalDrafts.Write(scope,null,0,
            new ManagerProposalDrafts.Body("",List.of(),List.of(excluded)))));
        var divided=plans.save(id,divide).getData().draft();
        assertEquals(ManagerProposalDrafts.Impact.BLOCKING,divided.impact());
        assertEquals(3,db.queryForObject("select count(distinct object_id) from order_proposal_object_versions where draft_id=? and source_ids=array[?] and object_id<>?",
            Integer.class,divided.id(),original,original));
        var reworkApi=new ScopeOffers(db,session,service,flags,plans);
        var source=UUID.randomUUID();
        db.update("""
            insert into order_drafts(id,user_id,order_id,base_scope_revision_id,version,schema_version,status,body)
            select ?,'p504-customer',order_id,id,1,3,'CONVERTED',body ||
            '{"step":"CHECKLISTS_READY","schemaVersion":3,"choices":[],"checklists":[],"baseline":{},"preview":{},"checklistConfigVersion":1}'::jsonb
            from order_scope_revisions where id=?
            """,source,scope);
        db.update("insert into order_submission_sources values(?,?)",source,id);
        var offer=reworkApi.publish(id,new ScopeOffers.Publish(scope,divided.id(),divided.version(),java.time.Instant.now().plusSeconds(3600))).getData();
        assertEquals(4,offer.changes().size());
        session.use("p504-customer",RoleCode.CUSTOMER);
        var answers=offer.changes().stream().map(line->new ScopeOffers.Vote(line.field(),ScopeOffers.Decision.ACCEPT,"")).toList();
        var accepted=reworkApi.reply(id,new ScopeOffers.Reply(offer.id(),offer.version(),answers,true)).getData();
        var consent=new ScopeOffers.Close(offer.id(),accepted.version(),offer.fingerprint(),true,null);
        assertThrows(ApiException.class,()->reworkApi.close(id,consent));
        assertEquals(source,reworkApi.reworkDraft(id,consent).getData());
        assertEquals(source,reworkApi.reworkDraft(id,consent).getData());
        assertEquals(3,db.queryForObject("select jsonb_array_length(body->'objects') from order_drafts where id=?",Integer.class,source));
        assertEquals(scope,db.queryForObject("select current_id from order_scope_heads where order_id=?",UUID.class,id));
        session.use("second",RoleCode.MANAGER);
        reworkApi.close(id,new ScopeOffers.Close(offer.id(),accepted.version(),offer.fingerprint(),false,"Revise"));
        assertEquals(3,db.queryForObject("select schema_version from order_drafts where id=?",Integer.class,source));
        System.out.println("Scope rework split, customer consent, idempotent open and withdrawal OK");
        db.execute("rollback to savepoint object_plan");
        System.out.println("Split lineage, source conflicts, empty scope, no evidence multiplication OK");
        var change=new ManagerProposalDrafts.Edit(field.key(),"New label","survey",ManagerProposalDrafts.Impact.INTERNAL);
        var write=new ManagerProposalDrafts.Write(scope,null,0,new ManagerProposalDrafts.Body("private note",List.of(change)));
        var stats=plans.preview(id,write).getData();
        assertEquals("area",stats.getFirst().field());
        assertEquals(0d,stats.getFirst().added());
        assertNull(plans.read(id,scope).getData().draft().id());
        var plan=plans.save(id,write).getData().draft();
        assertEquals(ManagerProposalDrafts.Impact.MATERIAL,plan.impact());
        assertThrows(ApiException.class,()->plans.save(id,write));
        assertThrows(ApiException.class,()->plans.read(id,UUID.randomUUID()));
        var next=plans.save(id,new ManagerProposalDrafts.Write(scope,plan.id(),1,
            new ManagerProposalDrafts.Body("private",List.of()))).getData();
        assertEquals(List.of(1L),next.checkpoints());
        var restore=plans.restore(id,new ManagerProposalDrafts.Restore(scope,plan.id(),2,1)).getData();
        assertNotEquals(plan.id(),restore.draft().id());
        assertEquals(plan.body(),restore.draft().body());
        assertEquals(before.fields(),restore.fields());
        var boundary=before.fields().stream().filter(v->v.key().startsWith("boundary/")).findFirst().orElseThrow();
        for(boolean outside:List.of(true,false)){
            var polygon=db.queryForObject("select ST_AsGeoJSON(ST_Translate(ST_Buffer(area,-0.0001),?,0)) from order_scope_revisions where id=?",
                    String.class,outside?0.01:0d,scope);
            var edit=new ManagerProposalDrafts.Edit(boundary.key(),polygon,"survey",ManagerProposalDrafts.Impact.INTERNAL);
            var redraw=new ManagerProposalDrafts.Write(scope,restore.draft().id(),restore.draft().version(),
                    new ManagerProposalDrafts.Body("",List.of(edit)));
            var delta=plans.preview(id,redraw).getData().stream().filter(v->v.field().equals(boundary.key())).findFirst().orElseThrow();
            assertEquals(outside,delta.outside());
            assertTrue(delta.removed()>0);
            assertTrue(delta.services()>0);
            if(outside)assertThrows(ApiException.class,()->plans.save(id,redraw));
            else assertEquals(ManagerProposalDrafts.Impact.BLOCKING,plans.save(id,redraw).getData().draft().impact());
        }
        assertEquals(scope,db.queryForObject("select current_id from order_scope_heads where order_id=?",UUID.class,id));
        System.out.println("Manager proposal scope isolation, impact, stale draft and checkpoint restore OK");
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertThrows(ApiException.class,()->plans.read(id,scope));
        assertEquals(1,api.published(id).getData().size());
        session.use("second",RoleCode.MANAGER);
        db.execute("SET CONSTRAINTS ALL IMMEDIATE");
        System.out.println("Survey report stale writes, publication, private fields, evidence, correction, readiness OK");
    }

    static void signedTest(JdbcTemplate db,Session session,String id,OrderWorkflowService service,WorkflowFeatures flags,
                           ScopeOffers api,ScopeOffers.Published offer) throws Exception {
        var files=testFiles(db,session,flags,new java.util.HashMap<>());
        var offline=new OfflineConfirmations(db,session,service,flags,files);
        var ref=new OfflineConfirmations.Ref(offer.id(),offer.version(),offer.fingerprint());
        var bytes=api.signing(id,offer.id()).getBody();
        var hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        for(boolean approve:new boolean[]{false,true}){
            session.use("second",RoleCode.MANAGER);
            var round=offline.open(id,ref).getData().evidence().round();
            if(approve)assertEquals("Checked document",offline.get(id).getData().lastRejection());
            assertEquals(round,offline.open(id,ref).getData().evidence().round());
            var slot=new OrderFiles.Slot(round,offer.id());
            var file=files.start(slot,new OrderFiles.Metadata("signed.pdf","application/pdf",bytes.length,hash)).id();
            files.part(slot,file,0,bytes);
            files.complete(slot,file);
            assertThrows(ApiException.class,()->offline.submit(id,new OfflineConfirmations.Scan(round,java.time.Instant.EPOCH,true)));
            offline.submit(id,new OfflineConfirmations.Scan(round,java.time.Instant.now(),true));
            var review=new OfflineConfirmations.Review(round,ref.fingerprint(),approve,"Checked document");
            assertThrows(ApiException.class,()->offline.review(id,review));
            session.use("p504-customer",RoleCode.CUSTOMER);
            assertThrows(ApiException.class,()->offline.get(id));
            session.use("calendar-admin",RoleCode.ADMIN);
            assertArrayEquals(bytes,offline.download(id,round).getBody());
            assertThrows(ApiException.class,()->offline.review(id,new OfflineConfirmations.Review(round,"stale",true,"Mismatch")));
            db.execute("savepoint changed_version");
            db.update("update order_scope_offer_states set version=version+1 where offer_id=?",offer.id());
            assertThrows(ApiException.class,()->offline.review(id,review));
            db.execute("rollback to savepoint changed_version");
            assertEquals(approve,offline.review(id,review).getData());
            assertThrows(ApiException.class,()->offline.review(id,review));
            assertEquals(approve?1:0,db.queryForObject("select count(*) from order_scope_confirmations where offer_id=?",Integer.class,offer.id()));
        }
        session.use("p504-customer",RoleCode.CUSTOMER);
        assertEquals("CONFIRMED",api.page(id,null).getData().status());
        assertTrue(api.confirmation(id,offer.id()).getBody().length>100);
    }

    static OrderFiles testFiles(JdbcTemplate db,Session session,WorkflowFeatures features,java.util.Map<String,byte[]> blobs){
        var manager=new DataSourceTransactionManager(db.getDataSource());
        var storage=(IMediaObjectStorage)java.lang.reflect.Proxy.newProxyInstance(
            IMediaObjectStorage.class.getClassLoader(),new Class[]{IMediaObjectStorage.class},(proxy,method,args)->switch(method.getName()){
                case "bucket" -> "fake";
                case "prefix" -> "test";
                case "put" -> {
                    String key=args[0].toString();
                    assertTrue(key.startsWith("test/orders/files/"));
                    blobs.put(key,((java.io.InputStream)args[3]).readAllBytes());
                    yield new IMediaObjectStorage.StoredObject("fake",key,null);
                }
                case "open" -> new IMediaObjectStorage.StoredObjectStream(
                    new java.io.ByteArrayInputStream(blobs.get(args[1])),null,null);
                default -> throw new AssertionError(method);
            });
        var cleanup=new ObjectCleanupOutbox(db,manager,new ObjectCleanupProperties()){
            public String reserveUpload(String b,String k,String t,String o){ return k; }
            public void protectReservation(String id){}
            public void cancelReservation(String id){}
            public String enqueue(String b,String k,String t,String o){ return k; }
        };
        return new OrderFiles(db,session,storage,cleanup,manager,features);
    }
    static void attachments(JdbcTemplate db,Session session,String order,String customer,UUID request,WorkflowFeatures features) throws Exception {
        var blobs=new java.util.HashMap<String,byte[]>();
        var files=testFiles(db,session,features,blobs);
        var v3=UUID.randomUUID();
        db.update("""
            insert into order_drafts(id,user_id,version,schema_version,body) values(?,?,1,3,
            '{"schemaVersion":3,"step":"CHECKLISTS_READY","objects":[],"area":{},"serviceApplications":[],
              "pairReasons":[],"customServiceRequests":[],"choices":[],"checklists":[],"baseline":{},"preview":{},
              "catalogVersion":1,"serviceConfigVersion":1,"checklistConfigVersion":1}')
            """,v3,customer);
        var preflight=new com.ondemandmonitoring.order.draft.OrderPreflight(db,session,null,null,null,null,null,files);
        int before=db.queryForObject("select count(*) from orders",Integer.class);
        var opened=preflight.open(v3,1).getData();
        assertEquals(opened,preflight.open(v3,1).getData());
        assertEquals(3,opened.terms().size());
        var evidence=new OrderFiles.Slot(opened.round(),opened.item());
        db.update("update order_preflight set confirmed_at=now(),confirmation_hash=repeat('a',64) where draft_id=?",v3);
        var proof=files.start(evidence,new OrderFiles.Metadata("access.pdf","application/pdf",100,"b".repeat(64)));
        assertTrue(db.queryForObject("select confirmed_at is null and confirmation_hash is null from order_preflight where draft_id=?",
                Boolean.class,v3));
        files.remove(evidence,proof.id());
        session.use("foreign",RoleCode.CUSTOMER);
        assertThrows(ApiException.class,()->preflight.open(v3,1));
        session.use(customer,RoleCode.CUSTOMER);
        assertThrows(ApiException.class,()->preflight.open(v3,2));
        assertEquals(before,db.queryForObject("select count(*) from orders",Integer.class));
        System.out.println("Preflight owner, draft version, file slot and no order creation OK");
        UUID scope=db.queryForObject("select current_id from order_scope_heads where order_id=?",UUID.class,order);
        db.execute("SAVEPOINT submission_receipt");
        var operation=UUID.randomUUID();
        db.update("insert into order_submission_sources(draft_id,order_id) values(?,?)",v3,order);
        db.update("""
          insert into order_submission_receipts(draft_id,draft_version,order_id,scope_id,checklist_revision,
              actor_id,operation_id,request_hash,snapshot)
          values(?,1,?,?,1,?,?,repeat('a',64),'{}')
          """,v3,order,scope,customer,operation);
        var submission=new com.ondemandmonitoring.order.draft.OrderSubmission(db,session,null,null,null,null,null,null,null);
        assertEquals(order,submission.receipt(v3,operation).getData().orderId());
        session.use("foreign",RoleCode.CUSTOMER);
        assertThrows(ApiException.class,()->submission.receipt(v3,operation));
        session.use(customer,RoleCode.CUSTOMER);
        db.execute("""
          DO $$ BEGIN
            UPDATE order_submission_receipts SET snapshot='{"tampered":true}' WHERE request_hash=repeat('a',64);
            RAISE EXCEPTION 'Mutable receipt';
          EXCEPTION WHEN check_violation THEN NULL; END $$;
          """);
        db.update("""
            insert into order_execution_plans(id,order_id,status,revision,version,created_at)
            values (?,?,'DRAFT',0,0,now())
            """,UUID.randomUUID().toString(),order);
        db.execute("SET CONSTRAINTS ALL IMMEDIATE");
        db.execute("ROLLBACK TO SAVEPOINT submission_receipt");
        System.out.println("Submission receipt permissions, immutability and initial execution plan OK");
        var slot=new OrderFiles.Slot(UUID.randomUUID(),UUID.randomUUID());
        var second=new OrderFiles.Slot(slot.round(),UUID.randomUUID());
        files.provision(slot.round(),"SUPPLEMENT",null,order,scope,request,java.util.Map.of(slot.item(),true,second.item(),false));
        assertThrows(ApiException.class,()->files.seal(slot.round()));
        var out=new java.io.ByteArrayOutputStream();
        var image=new java.awt.image.BufferedImage(640,640,java.awt.image.BufferedImage.TYPE_3BYTE_BGR);
        new java.util.Random(5).nextBytes(((java.awt.image.DataBufferByte)image.getRaster().getDataBuffer()).getData());
        javax.imageio.ImageIO.write(image,"png",out);
        byte[] data=out.toByteArray();
        int part=524288;
        assertTrue(data.length>part);
        var meta=new OrderFiles.Metadata("test.png","image/png",data.length,java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(data)));
        var id=files.start(slot,meta).id();
        var first=java.util.Arrays.copyOf(data,part);
        files.part(slot,id,0,first);
        files.part(slot,id,0,first);
        assertThrows(ApiException.class,()->files.complete(slot,id));
        assertEquals(java.util.List.of(0),files.start(slot,meta).parts());
        assertThrows(ApiException.class,()->files.seal(slot.round()));
        for(int i=1;i*part<data.length;i++)
            files.part(slot,id,i,java.util.Arrays.copyOfRange(data,i*part,Math.min(data.length,(i+1)*part)));
        var ready=files.complete(slot,id);
        assertEquals("READY",ready.state());
        assertEquals(ready,files.complete(slot,id));
        assertThrows(ApiException.class,()->files.download(second,id));
        assertEquals(ready,files.start(second,meta));
        assertEquals(1,blobs.size());
        files.remove(second,id);
        assertArrayEquals(data,files.download(slot,id).bytes());
        assertEquals(ObjectCleanupGuard.Decision.REFERENCED,files.inspect("fake",blobs.keySet().iterator().next(),id.toString()));
        session.use("other",RoleCode.CUSTOMER);
        assertThrows(ApiException.class,()->files.download(slot,id));
        session.use("p502-manager",RoleCode.MANAGER);
        assertThrows(ApiException.class,()->files.list(slot));
        session.use(customer,RoleCode.CUSTOMER);
        files.seal(slot.round());
        assertThrows(ApiException.class,()->files.remove(slot,id));
        session.use("p502-manager",RoleCode.MANAGER);
        assertArrayEquals(data,files.download(slot,id).bytes());
        session.use(customer,RoleCode.CUSTOMER);

        var draft=UUID.randomUUID();
        db.update("insert into order_drafts(id,user_id,version,body) values(?,?,1,'{\"step\":\"OBJECTS\",\"objects\":[]}')",draft,customer);
        var other=new OrderFiles.Slot(UUID.randomUUID(),slot.item());
        files.provision(other.round(),"DRAFT",draft,null,null,null,java.util.Map.of(other.item(),true));
        assertThrows(ApiException.class,()->files.download(other,id));
        db.execute("""
            DO $$ BEGIN
              INSERT INTO order_file_links(round_id,item_id,file_id)
                SELECT i.round_id,i.item_id,f.id FROM order_file_items i JOIN order_file_rounds r ON r.id=i.round_id
                CROSS JOIN order_files f WHERE r.kind='DRAFT' AND f.round_id<>r.id;
              RAISE EXCEPTION 'Cross-round reference accepted';
            EXCEPTION WHEN foreign_key_violation THEN NULL; END $$;
            """);
        var shared=files.start(other,meta);
        assertNotEquals(id,shared.id());
        files.remove(other,shared.id());
        for(int i=0;i<5;i++) files.start(other,new OrderFiles.Metadata("test.pdf","application/pdf",20*1048576,"%064x".formatted(i)));
        assertThrows(ApiException.class,()->files.start(other,meta));
        db.update("update order_files set expires_at=now()-interval '1 day' where round_id=?",other.round());
        assertTrue(db.queryForObject("select count(*) from odms_order_expiry_candidates",Integer.class)>0);
        files.expire();
        assertTrue(db.queryForObject("select count(*) from odms_order_expiry_candidates",Integer.class)>0);
        db.execute("""
            insert into roles(is_active,is_system_role,created_at,updated_at,role_id,code,name)
            values(true,false,now(),now(),gen_random_uuid(),'ADMIN','Admin') on conflict(code) do nothing;
            insert into users(email_verified,is_active,created_at,version,role_id,full_name,email,id)
            select true,true,now(),0,role_id,'Cleanup admin','cleanup-admin@example.invalid','cleanup-admin'
            from roles where code='ADMIN';
            insert into order_lifecycle_policies values(1,'cleanup-admin',now(),now(),true,false,14,'Cleanup test')
            """);
        files.expire();
        assertTrue(files.list(other).isEmpty());
        for(int i=0;i<10;i++) files.start(other,new OrderFiles.Metadata("test.pdf","application/pdf",100,"%064x".formatted(i)));
        assertThrows(ApiException.class,()->files.start(other,meta));
        assertEquals(ready,files.list(slot).getFirst());
        // Same customer and item, different order. Undo this incomplete fixture before deferred
        // checklist/workflow constraints are evaluated on the original complete order.
        db.execute("SAVEPOINT second_order");
        String otherOrder="snapshot-"+UUID.randomUUID();
        UUID otherScope=UUID.randomUUID(),otherRequest=UUID.randomUUID();
        db.update("""
            insert into orders(id,user_id,service_model,checklist_model,order_status,version,created_at,checklist_revision,
               start_time,end_time,data_retention_days,address,target_area,point)
            select ?,user_id,service_model,checklist_model,'PENDING',0,created_at,checklist_revision,
               start_time,end_time,data_retention_days,address,target_area,point from orders where id=?
            """,otherOrder,order);
        db.update("""
            insert into order_scope_revisions(id,order_id,revision,actor_id,reason,fingerprint,area,point,body,catalog,
                assessment,report,changes,fingerprint_version,service_snapshot)
            select ?,?,revision,actor_id,reason,fingerprint,area,point,body,catalog,assessment,report,changes,
                fingerprint_version,service_snapshot from order_scope_revisions where id=?
            """,otherScope,otherOrder,scope);
        db.update("insert into order_scope_heads(order_id,current_id) values(?,?)",otherOrder,otherScope);
        db.update("insert into order_workflows(order_id) values(?)",otherOrder);
        db.update("update order_workflows set stage='INITIAL_REVIEW',workflow_version=1,manager_id='p502-manager' where order_id=?",otherOrder);
        db.update("""
            update order_workflows set stage='WAITING_CUSTOMER_RESPONSE',workflow_version=2,
              resume_stage='INITIAL_REVIEW',request_kind='INFORMATION',request_id=? where order_id=?
            """,otherRequest,otherOrder);
        db.update("update orders set order_status='NEEDS_INFO',version=2 where id=?",otherOrder);
        var separate=new OrderFiles.Slot(UUID.randomUUID(),slot.item());
        files.provision(separate.round(),"SUPPLEMENT",null,otherOrder,otherScope,otherRequest,java.util.Map.of(slot.item(),true));
        assertTrue(files.list(separate).isEmpty());
        assertThrows(ApiException.class,()->files.download(separate,id));
        assertThrows(ApiException.class,()->files.remove(separate,id));
        assertThrows(ApiException.class,()->files.complete(separate,id));
        db.execute("ROLLBACK TO SAVEPOINT second_order");
        System.out.println("Cross-order access denied for same owner");
        System.out.println("Order attachments resume, dedup, permissions, quota, expiry and sealing OK");
    }
}
