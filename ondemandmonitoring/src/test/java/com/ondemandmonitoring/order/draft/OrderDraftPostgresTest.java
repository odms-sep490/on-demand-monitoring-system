package com.ondemandmonitoring.order.draft;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Target;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Level;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Kind;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Field;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Request;
import com.ondemandmonitoring.order.objectservice.ChecklistRequests.Priority;
import com.ondemandmonitoring.order.objectservice.ChecklistPois;
import com.ondemandmonitoring.order.objectservice.ChecklistBulk;
import com.ondemandmonitoring.order.objectservice.ChecklistContract.Selection;
import com.ondemandmonitoring.order.objectservice.ChecklistPreview.Choice;
import com.ondemandmonitoring.order.objectservice.ChecklistPois.Poi;
import com.ondemandmonitoring.order.objectservice.ChecklistContract.Role;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.media.cleanup.*;
import com.ondemandmonitoring.media.service.IMediaObjectStorage;
import com.ondemandmonitoring.order.catalog.*;
import com.ondemandmonitoring.order.catalog.ObjectCatalog.*;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.CustomRequest;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.FocusPoint;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Source;
import com.ondemandmonitoring.order.service.MonitoringAreaService;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.support.TestPropertySourceUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;

@EnabledIfEnvironmentVariable(
    named = "ODMS_TEST_JDBC_URL",
    matches =
        "jdbc:postgresql://127[.]0[.]0[.]1:(?!5433/)[0-9]+/odms_(fixture_verification|p2_copy|p2_empty)")
class OrderDraftPostgresTest {
  @Configuration
  @EnableMethodSecurity
  @EnableTransactionManagement(proxyTargetClass = true)
  @Import({
    OsmSearchController.class,
    OsmAdminController.class,
    OsmSearch.class,
    OsmCache.class,
    ScopeRepository.class,
    OrderScopeService.class,
    ScopeController.class,
    ScopeSubmission.class,
    ScopePhotoStore.class,
    ScopeSubmitController.class,
    DraftReferenceRepository.class,
    DraftReferenceController.class,
    DraftReferenceCleanup.class,
    ObjectCleanupOutbox.class,
    ObjectCleanupWorker.class,
    ObjectCleanupProperties.class,
    OrderDraftController.class,
    OrderDraftService.class,
    OrderDraftRepository.class,
    DraftValidator.class,
    ObjectCatalogSchema.class,
    ObjectCatalogRepository.class,
    ObjectCatalogService.class,
    AdminObjectCatalogController.class,
    CustomerObjectCatalogController.class
  })
  static class Config {
    @Bean
    org.springframework.transaction.support.TransactionTemplate transactions(
        DataSourceTransactionManager manager) {
      return new org.springframework.transaction.support.TransactionTemplate(manager);
    }

    @Bean
    com.ondemandmonitoring.order.service.IOrderService orderApi() {
      return mock(com.ondemandmonitoring.order.service.IOrderService.class);
    }

    @Bean
    com.ondemandmonitoring.order.service.IOrderAuthorizationService orderAuthorizationService() {
      return mock(com.ondemandmonitoring.order.service.IOrderAuthorizationService.class);
    }

    @Bean
    IMediaObjectStorage storage() {
      var s = mock(IMediaObjectStorage.class);
      when(s.bucket()).thenReturn("test-bucket");
      when(s.layout()).thenReturn(com.ondemandmonitoring.media.service.StorageLayout.DEFAULT);
      return s;
    }

    @Bean
    OverpassClient client() {
      return mock(OverpassClient.class);
    }

    @Bean
    com.ondemandmonitoring.review.repository.ReviewRegionPolicyRepository reviewRegions() {
      return mock(com.ondemandmonitoring.review.repository.ReviewRegionPolicyRepository.class);
    }

    @Bean
    MonitoringAreaService areas() {
      var regions =
          mock(com.ondemandmonitoring.review.repository.ReviewRegionPolicyRepository.class);
      var region = mock(com.ondemandmonitoring.review.domain.ReviewRegionPolicy.class);
      when(region.getServiceArea()).thenReturn(MonitoringAreaService.parse(square(106.1)));
      when(region.getMaxMonitoringAreaM2()).thenReturn(1000000L);
      when(regions.findAllByActiveTrueOrderByPriorityDescCodeAsc()).thenReturn(List.of(region));
      when(regions.measureSquareMeters(anyString())).thenReturn(1000d);
      return new MonitoringAreaService(regions, null);
    }

    @Bean
    JdbcTemplate jdbc(DriverManagerDataSource ds) {
      return new JdbcTemplate(ds);
    }

    @Bean
    DataSourceTransactionManager tx(DriverManagerDataSource ds) {
      return new DataSourceTransactionManager(ds);
    }

    @Bean
    AuthenticatedUserResolver actor() {
      var user = mock(AuthenticatedUserResolver.class);
      when(user.getCurrentUserId()).thenReturn("test-admin");
      return user;
    }
  }

  private static void role(String role) {
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                "tester", null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
  }

  private final String schema = "p2_" + UUID.randomUUID().toString().replace("-", "");
  private final String url = System.getenv("ODMS_TEST_JDBC_URL");

  private DriverManagerDataSource dataSource(String suffix) {
    return new DriverManagerDataSource(
        url + suffix, System.getenv("ODMS_TEST_DB_USER"), System.getenv("ODMS_TEST_DB_PASSWORD")) {
      @Override public java.sql.Connection getConnection() throws java.sql.SQLException {
        var connection=super.getConnection();
        if (!measureSql) return connection;
        return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
            getClass().getClassLoader(),new Class<?>[]{java.sql.Connection.class},(proxy,method,args)->{
              if (method.getName().equals("prepareStatement") || method.getName().equals("createStatement"))
                statementCount++;
              try { return method.invoke(connection,args); }
              catch (java.lang.reflect.InvocationTargetException error) { throw error.getCause(); }
            });
      }
    };
  }

  private boolean measureSql;
  private int statementCount;

  private final AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
  private ObjectCatalogService service;

  @BeforeEach
  void prepare(TestInfo info) throws Exception {
    new JdbcTemplate(dataSource("")).execute("CREATE SCHEMA " + schema);
    ctx.registerBean(
        DriverManagerDataSource.class, () -> dataSource("?currentSchema=" + schema + ",public"));
    TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
        ctx, "odms.objects.admin-enabled=true", "odms.objects.wizard-enabled=true");
    if (info.getTags().contains("draft-v2")) {
      TestPropertySourceUtils.addInlinedPropertiesToEnvironment(ctx,
          "odms.object-services.read-enabled=true", "odms.object-services.draft-enabled=true");
      TestPropertySourceUtils.addInlinedPropertiesToEnvironment(ctx,"odms.object-services.review-enabled=true");
      ctx.register(DraftServices.class,ManagerScopeReview.class,
          com.ondemandmonitoring.order.objectservice.ObjectServiceRepository.class);
    }
    ctx.register(Config.class);
    if(info.getTags().contains("draft-v3")) {
      TestPropertySourceUtils.addInlinedPropertiesToEnvironment(ctx,
          "odms.object-checklists.enabled=true","odms.object-checklists.draft-enabled=true");
      if(info.getTags().contains("snapshot-copy")) {
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(ctx,"odms.object-checklists.snapshot-sandbox=true");
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(ctx,"odms.object-checklists.review-enabled=true");
        ctx.register(ChecklistSnapshotSandbox.class,ManagerChecklistReview.class,ChecklistReadiness.class);
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(ctx,"odms.object-checklists.ai-enabled=true");
        ctx.register(ChecklistSuggestions.class);
        ctx.registerBean(ChecklistSuggestionProvider.class,()->mock(ChecklistSuggestionProvider.class));
      }
      if(info.getTags().contains("checklist-bulk"))
        TestPropertySourceUtils.addInlinedPropertiesToEnvironment(ctx,"odms.object-checklists.bulk-enabled=true");
      ctx.register(ChecklistDraftService.class,ChecklistDraftController.class,
          com.ondemandmonitoring.order.objectservice.ChecklistPreview.class);
      ctx.registerBean(org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate.class,
          ()->new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(ctx.getBean(JdbcTemplate.class)));
    }
    ctx.refresh();
    ctx.getBean(JdbcTemplate.class).execute("create table orders(id varchar(255) primary key)");
    if (info.getTags().contains("draft-v2")) {
      ctx.getBean(JdbcTemplate.class).execute("""
          CREATE TABLE services(id varchar PRIMARY KEY, code text UNIQUE, is_active boolean);
          CREATE TABLE service_checklists(service_id varchar, checklist_id varchar, display_order int, is_required boolean);
          CREATE TABLE checklist_definitions(id varchar, is_active boolean, content text);
          CREATE TABLE service_deliverables(service_id varchar, deliverable_type_id varchar);
          CREATE TABLE deliverable_types(id varchar, is_active boolean, name text, default_format text);
          INSERT INTO services VALUES ('legacy','AREA_MONITORING',true);
          INSERT INTO service_checklists VALUES ('legacy','c',1,true);
          INSERT INTO checklist_definitions VALUES ('c',true,'survey');
          INSERT INTO service_deliverables VALUES ('legacy','d');
          INSERT INTO deliverable_types VALUES ('d',true,'photo','jpg');
          """);
    }
    if(info.getTags().contains("draft-v3"))
      ctx.getBean(JdbcTemplate.class).execute("alter table checklist_definitions add column seed_code text");
    ctx.getBean(ObjectCatalogSchema.class).run(null);
    service = ctx.getBean(ObjectCatalogService.class);
    role("ADMIN");
  }

  @AfterEach
  void cleanup() {
    SecurityContextHolder.clearContext();
    ctx.close();

    new JdbcTemplate(dataSource("")).execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
  }

  static Map<String, Object> square(double east) {
    return Map.of(
        "type",
        "Polygon",
        "coordinates",
        List.of(
            List.of(
                List.of(106d, 10d),
                List.of(east, 10d),
                List.of(east, 10.001),
                List.of(106d, 10.001),
                List.of(106d, 10d))));
  }

  private final Area area = new Area(square(106.003), Shape.RECTANGLE, null, 0, "Test");
  private final Item whole =
      new Item(
          UUID.randomUUID(),
          "WHOLE_AREA",
          "All",
          "Khu vực giám sát thử nghiệm",
          Shape.WHOLE_AREA,
          null,
          Map.of("HEIGHT", new Answer(false, 40)));

  private Item building(double east, Answer floors) {
    return new Item(
        UUID.randomUUID(),
        "BUILDING",
        "Test",
        "Mô tả công trình thử nghiệm",
        Shape.RECTANGLE,
        square(east),
        Map.of("FLOORS", floors, "HEIGHT", new Answer(false, 40)));
  }

  private Save save(Item... items) {
    return new Save(UUID.randomUUID(), 0L, new Body(Step.READY, 1, area, List.of(items)));
  }

  @Test
  void creationSessionsDoNotConsumeOrRequireSavedDraftSlots() {
    var drafts = ctx.getBean(OrderDraftService.class);
    var body = new Body(Step.OBJECTS, 1, area, List.of());
    var first = drafts.startSession(new Save(UUID.randomUUID(), 0L, body));
    for (int n = 0; n < 5; n++) {
      drafts.startSession(new Save(UUID.randomUUID(), 0L, body));
      drafts.save(new Save(UUID.randomUUID(), 0L, body));
    }
    assertThrows(ApiException.class, () -> drafts.save(new Save(UUID.randomUUID(), 0L, body)));
    var last = drafts.startSession(new Save(UUID.randomUUID(), 0L, body));
    assertEquals(1, drafts.resumeSession(first.id()));
    assertEquals(1, drafts.resumeSession(last.id()));
  }

  @Test
  void resumeOnlyLiveOwnedCreationSessions() {
    var drafts = ctx.getBean(OrderDraftService.class);
    var id = UUID.randomUUID();
    var body = new Body(Step.OBJECTS,1,area,List.of());
    assertEquals(0, drafts.resumeSession(id));
    drafts.startSession(new Save(id,0L,body));
    assertEquals(1, drafts.resumeSession(id));
    assertEquals(1, drafts.get(id).version());
    assertEquals(0, ctx.getBean(OrderDraftRepository.class).resumeSession("other",id));
    assertTrue(drafts.session(id,true));
    assertEquals(0, drafts.resumeSession(id));
    var regular = UUID.randomUUID();
    drafts.save(new Save(regular,0L,body));
    assertEquals(0, drafts.resumeSession(regular));
  }

  @Test
  @Tag("draft-v2")
  void upgradeAndRetainScope() throws Exception {
    var drafts = ctx.getBean(OrderDraftService.class);
    var db = ctx.getBean(JdbcTemplate.class);
    var a = building(106.0015,new Answer(false,0));
    var b = building(106.002,new Answer(false,0));
    var id = UUID.randomUUID();
    drafts.save(new Save(id,0L,new Body(Step.OBJECTS,1,area,List.of(a,b))));
    UUID file = UUID.randomUUID();
    db.update("""
        INSERT INTO order_draft_references(file_id,draft_id,object_id,request_id,bucket,object_key,
          sha256,size_bytes,width,height,status) VALUES (?,?,?,?,'test','image',repeat('a',64),10,10,10,'UPLOADED')
        """,file,id,a.id(),UUID.randomUUID());
    var linked = new Item(a.id(),a.typeCode(),a.name(),a.description(),a.shape(),a.geometry(),
        a.answers(),null,false,null,List.of(file));
    var pair = drafts.inspect(id,1,null,null,0).pairs().getFirst();
    var reasons = Map.of(pair.signature(),"Independent structures");
    var v1 = drafts.save(new Save(id,1L,new Body(Step.READY,1,area,List.of(linked,b),reasons)));
    ctx.getBean(ObjectCatalogSchema.class).run(null);
    assertEquals(1,drafts.list().getFirst().schemaVersion());
    db.update("UPDATE object_service_profiles SET active=true WHERE catalog_service_id='legacy'");
    var options = drafts.options(id,2L);
    assertEquals(1,options.byType().size());
    assertEquals(1,options.services().size());
    assertEquals("photo",options.services().getFirst().outputs().getFirst().name());
    assertEquals("survey",options.services().getFirst().checklists().getFirst().content());
    assertEquals(2,options.validation().blockingIssues().size());
    assertEquals(v1,drafts.get(id));
    var app = new com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application(
        UUID.randomUUID(),a.id(),com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Source.CATALOG,
        options.services().getFirst().id(),null,"","","","","note",List.of(),true,true,List.of(),List.of());
    var candidate = new Body(Step.SERVICES,1,area,v1.body().objects(),reasons,2,1L,List.of(app),List.of(),List.of());
    var result = drafts.validateServices(id,2,candidate);
    assertEquals(1,result.completedObjectCount());
    assertEquals(b.id(),result.blockingIssues().getFirst().objectId());
    assertThrows(ApiException.class,()->drafts.save(new Save(id,2L,
        candidate.withObjects(Step.SERVICES_READY,candidate.objects(),reasons))));
    assertEquals(v1,drafts.get(id));
    var saved = drafts.save(new Save(id,2L,candidate));
    assertEquals(candidate,saved.body());
    assertEquals(saved,drafts.get(id));
    assertEquals(2,drafts.list().getFirst().schemaVersion());
    assertEquals("LINKED",db.queryForObject("SELECT status FROM order_draft_references WHERE file_id=?",String.class,file));
    assertThrows(ApiException.class,()->drafts.save(new Save(id,3L,v1.body())));
    assertThrows(ApiException.class,()->drafts.save(new Save(id,2L,candidate)));
    db.update("UPDATE order_service_settings SET version=2");
    assertThrows(ApiException.class,()->drafts.save(new Save(id,3L,candidate)));
    assertEquals(saved,drafts.get(id));
    var controller = ctx.getBean(OrderDraftController.class);
    assertThrows(AccessDeniedException.class,()->controller.options(id,3L));
    role("CUSTOMER");
    var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
    mvc.perform(get("/api/order-drafts/"+id+"/service-options?version=3"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.services[0].catalogServiceId").doesNotExist())
        .andExpect(jsonPath("$.data.validation.blockingIssues[0].code").value("CONFIG_CHANGED"));
    mvc.perform(post("/api/order-drafts/"+id+"/services/validate?version=3"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.valid").value(false));
    when(ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId()).thenReturn("another");
    assertThrows(ApiException.class,()->controller.options(id,null));
    assertThrows(ApiException.class,()->controller.validateServices(id,3,null));
  }

  @Test
  @Tag("draft-v2")
  void sharedRequestAndSplitRetainPhoto() {
    var drafts=ctx.getBean(OrderDraftService.class);
    var db=ctx.getBean(JdbcTemplate.class);
    var a=building(106.0015,new Answer(false,0));
    var b=building(106.002,new Answer(false,0));
    var id=UUID.randomUUID();
    var items=List.of(a,b);
    drafts.save(new Save(id,0L,new Body(Step.OBJECTS,1,area,items)));
    var files=ctx.getBean(DraftReferenceRepository.class);
    var photo=new DraftPhoto(new byte[100],8,6,"a".repeat(64));
    var file=files.reserve(id,a.id(),UUID.randomUUID(),"test","test",photo).id();
    files.finish(file,true);
    var shared=new CustomRequest(UUID.randomUUID(),"Survey","Survey on two buildings","","",List.of(file));
    var first=custom(UUID.randomUUID(),a.id(),shared.requestId(),List.of(),List.of(),List.of());
    var second=custom(UUID.randomUUID(),b.id(),shared.requestId(),List.of(),List.of(),List.of());
    var reasons=Map.of(drafts.inspect(id,1,null,null,0).pairs().getFirst().signature(),"Independent structures");
    var both=new Body(Step.SERVICES,1,area,items,reasons,2,1L,List.of(first,second),List.of(shared),List.of());
    drafts.save(new Save(id,1L,both));
    assertEquals(2,db.queryForObject("select count(distinct object_id) from order_draft_service_files",Integer.class));
    assertEquals(1,drafts.options(id,2L).validation().customRequestCount());
    var copy=new CustomRequest(UUID.randomUUID(),"Other survey",shared.description(),"","",List.of(file),shared.requestId());
    var split=new Body(Step.SERVICES,1,area,items,reasons,2,1L,List.of(first,
        custom(UUID.randomUUID(),b.id(),copy.requestId(),List.of(),List.of(),List.of())),List.of(shared,copy),List.of());
    applyPreview(drafts,id,2,split);
    assertEquals(split,drafts.get(id).body());
    assertEquals(1,files.files(id,"true").size());
    assertEquals(2,drafts.options(id,3L).validation().customRequestCount());
  }

  @Test
  @Tag("draft-v2")
  void phase3AcceptanceBudget() throws Exception {
    measureSql=true;
    var db=ctx.getBean(JdbcTemplate.class);
    db.update("update monitoring_object_settings set settings=jsonb_set(settings,'{objectLimit}','20')");
    var drafts=ctx.getBean(OrderDraftService.class);
    db.update("update deliverable_types set id=?",output.toString());
    var requests=new ArrayList<CustomRequest>();
    for(int i=0;i<3;i++) requests.add(new CustomRequest(UUID.randomUUID(),"Survey "+i,
        "Document the entire visible facade "+i,"","",List.of()));
    int[] baseline = new int[3];
    for(int count:List.of(1,20)) {
      var items=new ArrayList<Item>();
      var apps=new ArrayList<Application>();
      for(int i=0;i<count;i++) items.add(plot(i,4,.00008));
      var base=drafts.save(save(items.toArray(Item[]::new)));
      int files=0;
      for(int i=0;i<count;i++) {
        var item=items.get(i);
        double x=106.00025+(i%5)*.00055,y=10.00012+(i/5)*.00024;
        var photos=new ArrayList<UUID>();
        for(int n=0;n<(i<10?2:1);n++){
          var file=UUID.randomUUID();
          db.update("""
              insert into order_draft_references(file_id,draft_id,object_id,request_id,bucket,object_key,
                size_bytes,width,height,sha256,status)
              values(?,?,?,gen_random_uuid(),'test-bucket',?,100,8,6,?,'UPLOADED')
              """,file,base.id(),item.id(),file.toString(),String.format("%064x",++files));
          photos.add(file);
        }
        var points=new ArrayList<FocusPoint>();
        for(int p=0;p<5;p++) points.add(new FocusPoint(UUID.randomUUID(),x+p*.00001,y,"",p));
        apps.add(custom(UUID.randomUUID(),item.id(),requests.get(i%requests.size()).requestId(),
            List.of("d"),points,photos));
      }
      var body=new Body(Step.SERVICES_READY,1,area,items,Map.of(),2,1L,apps,
          requests.subList(0,count==1?1:3),List.of());
      long version=base.version();
      int bytes = new ObjectMapper().writeValueAsBytes(new Save(base.id(),version,body)).length;
      long[][] timings=new long[3][20];
      for(int i=-2;i<20;i++){
        statementCount=0;
        long start=System.nanoTime();
        var saved=drafts.save(new Save(base.id(),version,body));
        long write=System.nanoTime();
        int saves=statementCount;
        version=saved.version();
        var result=drafts.validateServices(base.id(),version,null);
        long checked=System.nanoTime();
        int checks=statementCount-saves;
        var options=drafts.options(base.id(),version);
        long loaded=System.nanoTime();
        assertTrue(result.valid(),result::toString);
        assertEquals(apps.size(),options.validation().serviceApplicationCount());
        int[] statements={saves,checks,statementCount-saves-checks};
        if (i==19) System.out.printf("P312 JDBC objects=%d save=%d validate=%d options=%d bytes=%d%n",
            count,saves,checks,statements[2],bytes);
        if(i>=0){
          for(int op=0;op<statements.length;op++) {
            assertTrue(statements[op]>0,"JDBC counter inactive");
            if(count==1) baseline[op]=Math.max(baseline[op],statements[op]);
            else assertTrue(statements[op]<=baseline[op]+2,
                "Check for per-object queries: "+Arrays.toString(statements)+" vs "+Arrays.toString(baseline));
          }
          timings[0][i]=write-start;
          timings[1][i]=checked-write;
          timings[2][i]=loaded-checked;
        }
      }
      for(var series:timings) Arrays.sort(series);
      System.out.printf(Locale.ROOT,"P312 objects=%d applications=%d points=%d files=%d p95_ms save=%.2f validate=%.2f options=%.2f%n",
          count,apps.size(),apps.size()*5,files,timings[0][18]/1e6,timings[1][18]/1e6,timings[2][18]/1e6);
      if(count==20) {
        measureBulkRecovery(drafts,base.id(),version,body);
        measureScopeRoundTrip(db,body);
      }
    }
  }

  private void measureBulkRecovery(OrderDraftService drafts,UUID id,long version,Body ready) {
    var body=ready.withObjects(Step.SERVICES,ready.objects(),ready.reasons());
    var saved=drafts.save(new Save(id,version,body));
    // Remove the first shared request from seven objects, then restore all 20 selections.
    var key=new BulkSelection.Key(Source.CUSTOM,body.customServiceRequests().getFirst().requestId());
    var remove=new BulkSelection(BulkSelection.Mode.REMOVE,body.objects().stream().map(Item::id).toList(),
        List.of(key),null,false,List.of());
    long[][] samples=new long[3][20];
    for(int i=-2;i<20;i++) {
      var preview=bulk(saved.version(),remove,null);
      statementCount=0;
      long start=System.nanoTime();
      var impact=drafts.preview(id,preview);
      long checked=System.nanoTime();
      int checks=statementCount;
      var removed=drafts.apply(id,bulk(saved.version(),remove,impact.confirmation()));
      long applied=System.nanoTime();
      int changes=statementCount-checks;
      var info=drafts.recovery(id).orElseThrow();
      saved=drafts.apply(id,new DraftRecovery.Change(info.version(),DraftRecovery.Operation.RESTORE,
          null,null,UUID.randomUUID(),info.confirmation()));
      long restored=System.nanoTime();
      assertEquals(13,removed.body().serviceApplications().size());
      assertEquals(body,saved.body());
      if(i>=0) {
        samples[0][i]=checked-start;
        samples[1][i]=applied-checked;
        samples[2][i]=restored-applied;
      }
      if(i==19) System.out.printf("P312 bulk JDBC preview=%d apply=%d recoveryAndRestore=%d%n",
          checks,changes,statementCount-checks-changes);
    }
    for(var series:samples) Arrays.sort(series);
    System.out.printf(Locale.ROOT,"P312 bulk p95_ms preview=%.2f apply=%.2f recoveryAndRestore=%.2f%n",
        samples[0][18]/1e6,samples[1][18]/1e6,samples[2][18]/1e6);
  }

  private void measureScopeRoundTrip(JdbcTemplate db, Body body) {
    var tx=ctx.getBean(org.springframework.transaction.support.TransactionTemplate.class);
    var scopes=ctx.getBean(ScopeRepository.class);
    var review=ctx.getBean(ManagerScopeReview.class);
    var permissions=ctx.getBean(com.ondemandmonitoring.order.service.IOrderAuthorizationService.class);
    when(permissions.canViewOrder("budget")).thenReturn(true);
    role("MANAGER");
    db.update("insert into orders values('budget')");
    var assessment=ctx.getBean(MonitoringAreaService.class).checkRegion(MonitoringAreaService.parse(area.coverageArea()));
    var selection=service.selection();
    var report=DraftGeometry.inspect(body,service.catalog(),Map.of(),null,null,0);
    long[] writes=new long[20], reads=new long[20];
    for(int i=-2;i<20;i++) {
      int sample=i;
      tx.executeWithoutResult(status->{
        status.setRollbackOnly();
        statementCount=0;
        long start=System.nanoTime();
        UUID revision=scopes.append("budget","test-admin","P312",null,body,selection,assessment,report);
        long written=System.nanoTime();
        int statements=statementCount;
        var issues=review.issues("budget",revision).getData();
        long loaded=System.nanoTime();
        assertEquals(revision,issues.revision());
        assertFalse(issues.issues().isEmpty());
        assertTrue(statements < 40,"Snapshot writes must stay batched");
        assertTrue(statementCount-statements <= 3,"Review must not issue per-object queries");
        if(sample>=0) {
          writes[sample]=written-start;
          reads[sample]=loaded-written;
        }
        if(sample==19) System.out.printf("P312 scope JDBC append=%d review=%d heap_mib=%d%n",
            statements,statementCount-statements,
            (Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())/1048576);
        if(sample==19) {
          assertEquals(100,db.queryForObject("select count(*) from order_object_service_focus_points where revision_id=?",Integer.class,revision));
          assertEquals(30,db.queryForObject("select count(*) from order_object_service_photos where revision_id=?",Integer.class,revision));
          assertEquals(190,db.queryForObject("select count(*) from order_monitoring_object_relations where revision_id=?",Integer.class,revision));
        }
      });
      assertNull(scopes.head("budget"));
    }
    Arrays.sort(writes);
    Arrays.sort(reads);
    System.out.printf(Locale.ROOT,"P312 scope p95_ms append=%.2f review=%.2f%n",writes[18]/1e6,reads[18]/1e6);
  }

  @Test
  @Tag("draft-v2")
  void batchCheckPointsAndHoles() {
    var db=ctx.getBean(JdbcTemplate.class);
    db.update("update monitoring_object_settings set settings=jsonb_set(settings,'{objectLimit}','20')");
    db.update("update order_service_settings set custom_per_object=5,per_order=100");
    db.update("update deliverable_types set id=?",output.toString());
    var validator=ctx.getBean(DraftServices.class);
    var requests=new ArrayList<CustomRequest>();
    for(int i=0;i<5;i++) requests.add(new CustomRequest(UUID.randomUUID(),"Survey "+i,
        "Detailed inspection of site","","",List.of()));
    var items=new ArrayList<Item>();
    var apps=new ArrayList<Application>();
    for(int i=1;i<=20;i++){
      var item=building(106.002,new Answer(false,0));
      items.add(item);
      var request=requests.get((i-1)%requests.size());
      var points=new ArrayList<FocusPoint>();
      for(int p=0;p<5;p++) points.add(new FocusPoint(UUID.randomUUID(),106.0002+p*0.0001,10.0005,"",p));
      apps.add(custom(UUID.randomUUID(),item.id(),request.requestId(),List.of("d"),points,List.of()));
      if(i==10||i==20) {
        var candidate=new Body(Step.SERVICES_READY,1,area,items,Map.of(),2,1L,apps,requests,List.of());
        var result=validator.validate(null,candidate);
        assertTrue(result.valid(),result.toString());
        assertEquals(i,result.serviceApplicationCount());
      }
    }
    var hole=List.of(List.of(106.0001,10.0001),List.of(106.0004,10.0001),
        List.of(106.0004,10.0008),List.of(106.0001,10.0008),List.of(106.0001,10.0001));
    var shape=Map.<String,Object>of("type","Polygon","coordinates",
        List.of(((List<?>)square(106.002).get("coordinates")).getFirst(),hole));
    var a=items.getFirst();
    items.set(0,new Item(a.id(),a.typeCode(),a.name(),a.description(),a.shape(),shape,a.answers()));
    var invalid=validator.validate(null,new Body(Step.SERVICES_READY,1,area,items,Map.of(),2,1L,apps,requests,List.of()));
    assertFalse(invalid.valid());
    assertTrue(invalid.blockingIssues().stream().allMatch(p->p.objectId().equals(a.id())&&p.code().name().equals("INVALID_POINT")));
  }

  @Test
  @Tag("draft-v2")
  void customSelectionPointsAndSharedPhotos() {
    var db = ctx.getBean(JdbcTemplate.class);
    var drafts = ctx.getBean(OrderDraftService.class);
    var files = ctx.getBean(DraftReferenceRepository.class);
    var id = drafts.save(save(whole)).id();
    var request = UUID.randomUUID();
    var app = UUID.randomUUID();
    var pending = new CustomRequest(request,"","","","",List.of());
    var incomplete = new Body(Step.SERVICES,1,area,List.of(whole),Map.of(),2,1L,
        List.of(custom(app,whole.id(),request,List.of(),List.of(),List.of())),List.of(pending),List.of());
    drafts.save(new Save(id,1L,incomplete));
    assertFalse(drafts.validateServices(id,2,incomplete).valid());
    db.update("update deliverable_types set id=? where id='d'",output.toString());
    db.update("update service_deliverables set deliverable_type_id=?",output.toString());
    assertEquals(output.toString(),drafts.options(id,2L).customOutputs().getFirst().id());
    var photo = new DraftPhoto(new byte[100],8,6,"b".repeat(64));
    var file = files.reserve(id,whole.id(),UUID.randomUUID(),"test-bucket","test-only",photo).id();
    files.finish(file,true);
    var shared = new CustomRequest(request,"Survey","Survey the entire building","","",List.of(file));
    var edge = new FocusPoint(UUID.randomUUID(),106,10,"Corner",0);
    var selection = custom(app,whole.id(),request,List.of("d"),List.of(edge),List.of(file));
    var complete = new Body(Step.SERVICES_READY,1,area,List.of(whole),Map.of(),2,1L,
        List.of(selection),List.of(shared),List.of());
    assertTrue(drafts.validateServices(id,2,complete).valid());
    drafts.save(new Save(id,2L,complete));
    assertEquals(complete,drafts.get(id).body());
    assertEquals(2,db.queryForObject("select count(*) from order_draft_service_files",Integer.class));
    var other = drafts.save(save(whole)).id();
    assertThrows(ApiException.class,()->drafts.save(new Save(other,1L,complete)));
    assertEquals(1,drafts.get(other).version());
    var second = new CustomRequest(UUID.randomUUID()," SURVEY ","Survey  the entire building","","",List.of());
    var duplicate = new Body(Step.SERVICES,1,area,List.of(whole),Map.of(),2,1L,List.of(selection,
        custom(UUID.randomUUID(),whole.id(),second.requestId(),List.of("d"),List.of(),List.of())),
        List.of(shared,second),List.of());
    assertThrows(ApiException.class,()->drafts.save(new Save(id,3L,duplicate)));
    for (var bad : List.of(
        custom(app,whole.id(),request,List.of("bad"),List.of(),List.of()),
        custom(app,whole.id(),request,List.of("d"),List.of(new FocusPoint(edge.id(),105,10,"",0)),List.of()),
        custom(app,whole.id(),request,List.of("d"),List.of(edge,edge),List.of()),
        custom(app,whole.id(),request,List.of("d"),List.of(),List.of(UUID.randomUUID())))) {
      var candidate = new Body(Step.SERVICES,1,area,List.of(whole),Map.of(),2,1L,
          List.of(bad),List.of(shared),List.of());
      assertThrows(ApiException.class,()->drafts.save(new Save(id,3L,candidate)));
    }
    var onlyShared = new Body(Step.SERVICES,1,area,List.of(whole),Map.of(),2,1L,
        incomplete.serviceApplications(),List.of(shared),List.of());
    applyPreview(drafts,id,3,onlyShared);
    assertEquals(1,db.queryForObject("select count(*) from order_draft_service_files",Integer.class));
    assertEquals("LINKED",files.files(id,"true").getFirst().status());
    applyPreview(drafts,id,4,incomplete);
    assertEquals("DETACHED",files.files(id,"true").getFirst().status());
    assertEquals(1,db.queryForObject("select count(*) from order_draft_recovery_points",Integer.class));
    db.update("update order_draft_references set changed_at=now()-interval '25 hours'");
    ctx.getBean(DraftReferenceCleanup.class).sweep();
    assertEquals(1,files.files(id,"true").size());
    var tx=ctx.getBean(org.springframework.transaction.support.TransactionTemplate.class);
    tx.executeWithoutResult(status->{
      restore(drafts,id);
      status.setRollbackOnly();
    });
    assertEquals("DETACHED",files.files(id,"true").getFirst().status());
    assertEquals(5,drafts.get(id).version());
    var restored=restore(drafts,id);
    assertEquals(6,restored.version());
    assertEquals(onlyShared,restored.body());
    assertEquals("LINKED",files.files(id,"true").getFirst().status());
    assertEquals(1,db.queryForObject("select count(*) from order_draft_service_files",Integer.class));
    assertTrue(drafts.recovery(id).isEmpty());
  }

  private OrderDraft applyPreview(OrderDraftService drafts,UUID id,long version,Body next) {
    var change=new DraftRecovery.Change(version,DraftRecovery.Operation.CHANGE,next,null,null,null);
    var impact=drafts.preview(id,change);
    assertEquals(version,drafts.get(id).version());
    var confirmed=new DraftRecovery.Change(version,change.operation(),next,null,UUID.randomUUID(),impact.confirmation());
    var saved=drafts.apply(id,confirmed);
    assertEquals(saved,drafts.apply(id,confirmed));
    return saved;
  }

  private OrderDraft restore(OrderDraftService drafts,UUID id) {
    var info=drafts.recovery(id).orElseThrow();
    var request=new DraftRecovery.Change(info.version(),DraftRecovery.Operation.RESTORE,null,null,
        UUID.randomUUID(),info.confirmation());
    var restored=drafts.apply(id,request);
    assertEquals(restored,drafts.apply(id,request));
    return restored;
  }

  @Test
  @Tag("draft-v2")
  void previewRestoreVersionExpiryAndOwner() throws Exception {
    var drafts=ctx.getBean(OrderDraftService.class);
    var db=ctx.getBean(JdbcTemplate.class);
    var id=UUID.randomUUID();
    var a=building(106.001,new Answer(false,0));
    var before=new Body(Step.OBJECTS,1,area,List.of(a),Map.of(),2,1L,List.of(),List.of(),List.of());
    var empty=before.withObjects(Step.OBJECTS,List.of(),Map.of());
    drafts.save(new Save(id,0L,before));
    assertThrows(ApiException.class,()->drafts.save(new Save(id,1L,empty)));
    var change=new DraftRecovery.Change(1,DraftRecovery.Operation.CHANGE,empty,null,null,null);
    var impact=drafts.preview(id,change);
    assertEquals(1,impact.objects().removed());
    assertTrue(drafts.recovery(id).isEmpty());
    var incomplete=empty.withObjects(Step.SERVICES_READY,List.of(a),Map.of());
    var blocked=drafts.preview(id,new DraftRecovery.Change(1,change.operation(),incomplete,null,null,null));
    assertFalse(blocked.canApply());
    assertThrows(ApiException.class,()->drafts.apply(id,new DraftRecovery.Change(1,change.operation(),
        incomplete,null,UUID.randomUUID(),blocked.confirmation())));
    assertTrue(drafts.recovery(id).isEmpty());
    var wrong=new DraftRecovery.Change(1,change.operation(),before,null,UUID.randomUUID(),impact.confirmation());
    assertThrows(ApiException.class,()->drafts.apply(id,wrong));
    assertTrue(drafts.recovery(id).isEmpty());
    applyPreview(drafts,id,1,empty);
    var info=drafts.recovery(id).orElseThrow();
    assertFalse(info.editedSince());
    assertEquals(1L,info.baseVersion());
    var controller=ctx.getBean(OrderDraftController.class);
    assertThrows(AccessDeniedException.class,()->controller.recovery(id));
    role("CUSTOMER");
    var mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
    mvc.perform(get("/api/order-drafts/"+id+"/recovery")).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.version").value(2))
        .andExpect(jsonPath("$.data.operationType").value("RESTORE"))
        .andExpect(jsonPath("$.data.body").doesNotExist());
    var stale=new DraftRecovery.Change(2,DraftRecovery.Operation.RESTORE,null,null,UUID.randomUUID(),info.confirmation());
    drafts.save(new Save(id,2L,empty.withObjects(Step.OBJECTS,List.of(whole),Map.of())));
    assertThrows(ApiException.class,()->drafts.apply(id,stale));
    assertTrue(drafts.recovery(id).orElseThrow().editedSince());
    db.update("update order_service_settings set version=2");
    assertFalse(drafts.recovery(id).orElseThrow().canApply());
    assertThrows(ApiException.class,()->restore(drafts,id));
    assertEquals(3,drafts.get(id).version());
    db.update("update order_service_settings set version=1");
    var recovered=restore(drafts,id);
    assertEquals(4,recovered.version());
    assertEquals(before,recovered.body());
    applyPreview(drafts,id,4,empty);
    var actor=ctx.getBean(AuthenticatedUserResolver.class);
    var owner=actor.getCurrentUserId();
    when(actor.getCurrentUserId()).thenReturn("foreign");
    assertThrows(ApiException.class,()->drafts.recovery(id));
    assertThrows(ApiException.class,()->drafts.apply(id,stale));
    when(actor.getCurrentUserId()).thenReturn(owner);
    var point=drafts.recovery(id).orElseThrow();
    db.update("update order_draft_recovery_points set created_at=now()-interval '24 hours',expires_at=now()");
    assertTrue(drafts.recovery(id).isEmpty());
    assertThrows(ApiException.class,()->drafts.apply(id,new DraftRecovery.Change(5,stale.operation(),null,null,
        UUID.randomUUID(),point.confirmation())));
    ctx.getBean(DraftReferenceCleanup.class).sweep();
    assertEquals(0,db.queryForObject("select count(*) from order_draft_recovery_points",Integer.class));
    assertEquals(5,drafts.get(id).version());
  }

  @Test
  @Tag("draft-v2")
  void allocateSplitWholeAndRemoveLast() throws Exception {
    var drafts=ctx.getBean(OrderDraftService.class);
    var db=ctx.getBean(JdbcTemplate.class);
    var id=UUID.randomUUID();
    var parent=building(106.002,new Answer(false,0));
    var request=new CustomRequest(UUID.randomUUID(),"Survey","Inspect this building","","",List.of());
    var appId=UUID.randomUUID();
    var poi=new FocusPoint(UUID.randomUUID(),106.0005,10.0005,"Roof",0);
    java.util.function.Function<Item,Application> at=i->new Application(appId,i.id(),Source.CUSTOM,
        null,request.requestId(),"","purpose","","","retain",List.of(),true,true,List.of(poi),List.of());
    java.util.function.BiFunction<List<Item>,Item,Body> scope=(items,target)->new Body(
        Step.OBJECTS,1,area,items,Map.of(),2,1L,List.of(at.apply(target)),List.of(request),List.of());
    var original=scope.apply(List.of(parent),parent);
    drafts.save(new Save(id,0L,original));
    var children=drafts.inspect(id,1,parent.id(),"X",50).split().stream()
        .map(g->new Item(UUID.randomUUID(),"BUILDING","part","",Shape.POLYGON,g,Map.of(),null,false,parent.id()))
        .toList();
    var unrelated=building(106.001,new Answer(false,0));
    assertFalse(drafts.preview(id,new DraftRecovery.Change(1,DraftRecovery.Operation.CHANGE,
        scope.apply(List.of(unrelated),unrelated),null,null,null)).canApply());
    var split=scope.apply(children,children.getFirst());
    assertThrows(ApiException.class,()->drafts.save(new Save(id,1L,split)));
    db.update("update order_service_settings set allow_bulk=false");
    var saved=applyPreview(drafts,id,1,split);
    assertEquals(List.of(at.apply(children.getFirst())),saved.body().serviceApplications());
    var verify=new org.springframework.core.io.ClassPathResource(
        "seeddata/migrations/verify_scope_allocation.sql").getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    db.execute(verify);
    assertEquals(original,restore(drafts,id).body());
    var all=scope.apply(List.of(whole),whole);
    assertEquals(all,applyPreview(drafts,id,3,all).body());
    var drawn=scope.apply(List.of(unrelated),unrelated);
    assertEquals(drawn,applyPreview(drafts,id,4,drawn).body());
    var empty=new Body(Step.OBJECTS,1,area,List.of(),Map.of(),2,1L,List.of(),List.of(),List.of());
    assertEquals(empty,applyPreview(drafts,id,5,empty).body());
    db.execute(verify);
    assertEquals(drawn,restore(drafts,id).body());
  }

  @Test
  @Tag("draft-v2")
  void retainUnavailableSelectionOnlyForRepair() {
    var db=ctx.getBean(JdbcTemplate.class);
    var drafts=ctx.getBean(OrderDraftService.class);
    db.update("update object_service_profiles set active=true where catalog_service_id='legacy'");
    var id=UUID.randomUUID();
    var item=building(106.002,new Answer(false,0));
    drafts.save(new Save(id,0L,new Body(Step.OBJECTS,1,area,List.of(item))));
    var service=drafts.options(id,1L).services().getFirst().id();
    var app=new Application(UUID.randomUUID(),item.id(),Source.CATALOG,service,null,"","","","","notes",
        List.of(),true,true,List.of(),List.of());
    var body=new Body(Step.SERVICES,1,area,List.of(item),Map.of(),2,1L,List.of(app),List.of(),List.of());
    drafts.save(new Save(id,1L,body));
    assertEquals(1,db.update("""
        update monitoring_object_type_services
        set compatibility='NOT_SUPPORTED',reason_vi='Không hỗ trợ',reason_en='Unavailable'
        where service_id=? and object_type_code='BUILDING'
        """,service));
    var back=body.withObjects(Step.OBJECTS,List.of(item),Map.of());
    assertEquals(back,drafts.save(new Save(id,2L,back)).body());
    assertFalse(drafts.validateServices(id,3L,body).valid());
    assertThrows(ApiException.class,()->drafts.save(new Save(id,3L,
        body.withObjects(Step.SERVICES_READY,List.of(item),Map.of()))));
    var cleared=new Body(Step.SERVICES,1,area,List.of(item),Map.of(),2,1L,List.of(),List.of(),List.of());
    applyPreview(drafts,id,3,cleared);
    assertThrows(ApiException.class,()->drafts.save(new Save(id,4L,body)));
  }

  private final UUID output=UUID.randomUUID();

  private Application custom(UUID id, UUID obj, UUID request,List<String> outputs,List<FocusPoint> points,List<UUID> photos) {
    return new Application(id,obj,Source.CUSTOM,null,request,"","","","","",
        outputs.stream().map(x->"d".equals(x)?output:UUID.randomUUID()).toList(),false,false,points,photos);
  }

  @Test
  @Tag("draft-v2")
  void bulkSelectionAtomicityAndRecovery() throws Exception {
    var db=ctx.getBean(JdbcTemplate.class);
    var drafts=ctx.getBean(OrderDraftService.class);
    db.update("update object_service_profiles set active=true where catalog_service_id='legacy'");
    var a=building(106.0015,new Answer(false,0));
    var b=building(106.002,new Answer(false,0));
    var id=UUID.randomUUID();
    var items=List.of(a,b);
    drafts.save(new Save(id,0L,new Body(Step.OBJECTS,1,area,items)));
    var reasons=Map.of(drafts.inspect(id,1,null,null,0).pairs().getFirst().signature(),"Independent structures");
    var shared=new CustomRequest(UUID.randomUUID(),"Survey","Inspect both buildings","","",List.of());
    var source=new Application(UUID.randomUUID(),a.id(),Source.CUSTOM,null,shared.requestId(),
        "source reason","purpose","north","result","note",List.of(),true,true,
        List.of(new FocusPoint(UUID.randomUUID(),106.0005,10.0005,"private",0)),List.of());
    var body=new Body(Step.SERVICES,1,area,items,reasons,2,1L,List.of(source),List.of(shared),List.of());
    drafts.save(new Save(id,1L,body));
    var service=drafts.options(id,2L).services().getFirst().id();
    var catalog=new BulkSelection.Key(Source.CATALOG,service);
    var custom=new BulkSelection.Key(Source.CUSTOM,shared.requestId());
    var targets=List.of(a.id(),b.id());
    var add=new BulkSelection(BulkSelection.Mode.ADD,List.of(b.id()),List.of(catalog),null,false,List.of());
    var preview=drafts.preview(id,bulk(2,add,null));
    assertTrue(preview.canApply());
    assertEquals(1,preview.applications().added());
    assertEquals(body,drafts.get(id).body());
    assertTrue(drafts.recovery(id).isEmpty());
    var subset=new BulkSelection(BulkSelection.Mode.ADD,List.of(a.id()),List.of(catalog),null,false,List.of());
    assertThrows(ApiException.class,()->drafts.apply(id,bulk(2,subset,preview.confirmation())));
    db.update("update order_service_settings set allow_bulk=false");
    assertThrows(ApiException.class,()->drafts.apply(id,bulk(2,add,preview.confirmation())));
    db.update("update order_service_settings set allow_bulk=true");
    var mixed=new BulkSelection(BulkSelection.Mode.ADD,targets,List.of(catalog),null,false,List.of());
    var invalid=drafts.preview(id,bulk(2,mixed,null));
    assertFalse(invalid.canApply());
    assertFalse(invalid.bulk().rows().getFirst().blocked().isEmpty());
    assertTrue(invalid.bulk().rows().getLast().blocked().isEmpty());
    assertThrows(ApiException.class,()->drafts.apply(id,bulk(2,mixed,invalid.confirmation())));
    assertEquals(2,drafts.get(id).version());
    assertEquals(body,drafts.get(id).body());
    var command=bulk(2,add,preview.confirmation());
    var added=drafts.apply(id,command);
    assertEquals(3,added.version());
    assertEquals(added,drafts.apply(id,command));
    var repeated=drafts.preview(id,bulk(3,add,null));
    assertFalse(repeated.canApply());
    assertEquals(0,repeated.applications().added());
    assertEquals(1,repeated.bulk().rows().getFirst().existing());
    var copy=new BulkSelection(BulkSelection.Mode.COPY,List.of(b.id()),List.of(custom),a.id(),false,List.of());
    assertFalse(drafts.preview(id,bulk(3,copy,null)).canApply());
    var clearB=new BulkSelection(BulkSelection.Mode.REMOVE,List.of(b.id()),List.of(catalog),null,false,List.of());
    assertEquals(List.of(source),applyBulk(drafts,id,3,clearB).body().serviceApplications());
    var copied=applyBulk(drafts,id,4,copy);
    var target=copied.body().serviceApplications().getLast();
    assertEquals(shared.requestId(),target.customRequestId());
    assertTrue(target.outputAdvice() && target.checklistAdvice());
    assertTrue(target.focusPoints().isEmpty()&&target.notes().isEmpty()&&target.reason().isEmpty());
    var replace=new BulkSelection(BulkSelection.Mode.REPLACE,targets,List.of(catalog),null,true,List.of());
    var replaced=applyBulk(drafts,id,5,replace);
    assertTrue(replaced.body().customServiceRequests().isEmpty());
    assertEquals(2,replaced.body().serviceApplications().size());
    assertEquals(copied.body(),restore(drafts,id).body());
    var keepCustom=new BulkSelection(BulkSelection.Mode.REPLACE,targets,List.of(catalog),null,false,List.of());
    var kept=drafts.preview(id,bulk(7,keepCustom,null));
    assertFalse(kept.canApply());
    assertEquals(0,kept.applications().removed());
    var remove=new BulkSelection(BulkSelection.Mode.REMOVE,targets,List.of(custom),null,false,List.of());
    var removed=applyBulk(drafts,id,7,remove);
    assertTrue(removed.body().serviceApplications().isEmpty());
    assertTrue(removed.body().customServiceRequests().isEmpty());
    // Keep the profile eligible through its other supported object types.
    assertEquals(1,db.update("update monitoring_object_type_services set compatibility='REVIEW_REQUIRED' where service_id=? and object_type_code=?",service,a.typeCode()));
    var missing=drafts.preview(id,bulk(8,mixed,null));
    assertFalse(missing.canApply());
    assertEquals(1,missing.bulk().rows().getFirst().needs().size());
    var explained=new BulkSelection(BulkSelection.Mode.ADD,targets,List.of(catalog),null,false,
        targets.stream().map(t->new BulkSelection.Explanation(t,service,null,"Survey required")).toList());
    role("CUSTOMER");
    var mvc=MockMvcBuilders.standaloneSetup(ctx.getBean(OrderDraftController.class)).build();
    mvc.perform(post("/api/order-drafts/"+id+"/changes/preview").contentType("application/json")
        .content(new ObjectMapper().writeValueAsString(bulk(8,explained,null))))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.canApply").value(true))
        .andExpect(jsonPath("$.data.bulk.rows[1].added").value(1));
    assertEquals(9,applyBulk(drafts,id,8,explained).version());
    var verify=new org.springframework.core.io.ClassPathResource(
        "seeddata/migrations/verify_bulk_selections.sql")
        .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    db.execute(verify);
    db.update("delete from order_draft_change_receipts where draft_id=?",id);
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.execute(verify));
  }

  private DraftRecovery.Change bulk(long version,BulkSelection plan,String confirmation) {
    return new DraftRecovery.Change(version,DraftRecovery.Operation.BULK,null,null,
        UUID.randomUUID(),confirmation,plan);
  }

  private OrderDraft applyBulk(OrderDraftService drafts,UUID id,long version,BulkSelection plan) {
    var info=drafts.preview(id,bulk(version,plan,null));
    assertTrue(info.canApply(),info.toString());
    return drafts.apply(id,bulk(version,plan,info.confirmation()));
  }

  @Test
  @Tag("draft-v2")
  void catalogSelectionRoundTripAndRules() {
    var db = ctx.getBean(JdbcTemplate.class);
    var drafts = ctx.getBean(OrderDraftService.class);
    db.execute("""
        INSERT INTO services VALUES ('second','FOREST_MONITORING',true);
        INSERT INTO service_checklists VALUES ('second','c',1,true);
        INSERT INTO service_deliverables VALUES ('second','d');
        UPDATE object_service_profiles SET catalog_service_id='second' WHERE code='FOREST_MONITORING';
        UPDATE object_service_profiles SET active=true WHERE catalog_service_id IS NOT NULL;
        UPDATE monitoring_object_type_services SET compatibility='REVIEW_REQUIRED'
          WHERE object_type_code='WHOLE_AREA' AND service_id IN
            (SELECT id FROM object_service_profiles WHERE catalog_service_id='second');
        INSERT INTO service_combination_rules(a,b,action,message_vi,message_en)
          SELECT x.id,y.id,'REQUIRE_REASON','why','why' FROM object_service_profiles x
          JOIN object_service_profiles y ON x.id<y.id WHERE x.active AND y.active;
        UPDATE order_service_settings SET per_object=3;
        """);
    var saved = drafts.save(save(whole));
    var id = saved.id();
    var options = drafts.options(id,1L).byType().get("WHOLE_AREA");
    assertEquals(2,options.size());
    var first = UUID.randomUUID();
    var second = UUID.randomUUID();
    var a = selection(first,options.getFirst().serviceId(),"");
    var b = selection(second,options.getLast().serviceId(),"");
    var partial = new Body(Step.SERVICES,1,area,List.of(whole),Map.of(),2,1L,List.of(a,b),List.of(),List.of());
    var issues=drafts.validateServices(id,1,partial).blockingIssues();
    assertTrue(issues.stream().anyMatch(p->p.code().name().equals("LIMIT_EXCEEDED")));
    assertTrue(issues.stream().anyMatch(p->p.code().name().equals("REASON_REQUIRED")));
    assertThrows(ApiException.class,()->drafts.save(new Save(id,1L,partial)));
    var reason = new com.ondemandmonitoring.order.objectservice.ObjectServiceContract.PairReason(
        whole.id(),second,first,"Both are needed");
    var explained=selection(second,b.serviceId(),"Trees in the area");
    var pair=new Body(Step.SERVICES_READY,1,area,List.of(whole),Map.of(),2,1L,
        List.of(a,explained),List.of(),List.of(reason));
    var blocked=drafts.validateServices(id,1,pair).blockingIssues();
    assertEquals(List.of("LIMIT_EXCEEDED"),blocked.stream().map(p->p.code().name()).toList());
    assertThrows(ApiException.class,()->drafts.save(new Save(id,1L,pair)));
    assertEquals(1,drafts.get(id).version());
    var pending=new Body(Step.SERVICES,1,area,List.of(whole),Map.of(),2,1L,List.of(b),List.of(),List.of());
    drafts.save(new Save(id,1L,pending));
    assertFalse(drafts.validateServices(id,2,pending).valid());
    var complete=new Body(Step.SERVICES_READY,1,area,List.of(whole),Map.of(),2,1L,
        List.of(explained),List.of(),List.of());
    var result=drafts.validateServices(id,2,complete);
    assertTrue(result.valid(),result.toString());
    assertTrue(result.warnings().isEmpty());
    assertEquals(1,result.managerReviewCount());
    drafts.save(new Save(id,2L,complete));
    assertEquals(complete,drafts.get(id).body());
    for (var invalid : List.of(selection(first,b.serviceId(),""),selection(second,a.serviceId(),""),
        selection(UUID.randomUUID(),a.serviceId(),""))) {
      var bad = new Body(Step.SERVICES,1,area,List.of(whole),Map.of(),2,1L,List.of(a,invalid),List.of(),List.of());
      assertThrows(ApiException.class,()->drafts.save(new Save(id,3L,bad)));
    }
    db.update("UPDATE service_combination_rules SET action='WARNING'");
    assertTrue(drafts.validateServices(id,3,complete).valid());
    assertEquals(List.of("COMBINATION_WARNING"),drafts.validateServices(id,3,partial).warnings()
        .stream().map(p->p.code().name()).toList());
    db.update("UPDATE service_combination_rules SET action='BLOCK'");
    assertTrue(drafts.validateServices(id,3,partial).blockingIssues().stream()
        .anyMatch(p->p.code().name().equals("COMBINATION_BLOCKED")));
    assertThrows(ApiException.class,()->drafts.save(new Save(id,3L,partial)));
    assertEquals(complete,drafts.get(id).body());
  }

  @Test @Tag("draft-v2") @Tag("draft-v3")
  void checkPoiBoundaryAndFullGeometry() {
    var db=ctx.getBean(JdbcTemplate.class);
    String zone="POLYGON((106 10,106.003 10,106.003 10.001,106 10.001,106 10),"+
        "(106.001 10.0004,106.002 10.0004,106.002 10.0006,106.001 10.0006,106.001 10.0004))";
    String object="POLYGON((106 10,106.001 10,106.001 10.001,106 10.001,106 10))";
    java.util.function.Function<String,String> check=g->db.queryForObject(
        "select odms_poi_coverage(ST_GeomFromText(?,4326),ST_GeomFromText(?,4326),ST_GeomFromText(?,4326))",
        String.class,zone,object,g);
    assertEquals("INSIDE",check.apply("POINT(106 10)"));
    assertEquals("NEAR",check.apply("POINT(106.00102 10.0001)"));
    assertEquals("REVIEW",check.apply("POINT(106.00106 10.0001)"));
    assertEquals("TOO_FAR",check.apply("POINT(106.0012 10.0001)"));
    assertEquals("OUTSIDE",check.apply("POINT(105.999999 10.0001)"));
    assertEquals("OUTSIDE",check.apply("LINESTRING(106.0009 10.0005,106.0021 10.0005)"));
    assertEquals("OUTSIDE",check.apply("POLYGON((106 10,106.003 10,106 10.001,106 10))"));
    assertEquals("INVALID",check.apply("POLYGON((106 10,106.001 10.001,106 10.001,106.001 10,106 10))"));
  }

  @Test @Tag("draft-v2") @Tag("draft-v3")
  void phase417PreviewBudgetAndOwnerIsolation() throws Exception {
    var db=ctx.getBean(JdbcTemplate.class);
    db.update("update monitoring_object_settings set settings=jsonb_set(settings,'{objectLimit}','20')");
    var drafts=ctx.getBean(OrderDraftService.class);
    var api=ctx.getBean(ChecklistDraftController.class);
    var user=ctx.getBean(AuthenticatedUserResolver.class);
    db.execute("""
        UPDATE object_service_profiles SET active=true WHERE catalog_service_id='legacy';
        INSERT INTO service_checklist_object_rules(profile_id,code,revision,state,policy,actor_id)
        SELECT id,'GEN01',1,'PUBLISHED','{"mode":"RECOMMENDED","count":{"min":1,"standard":2,"max":4}}','admin'
        FROM object_service_profiles WHERE catalog_service_id='legacy';
        """);
    int budget=0;
    measureSql=true;
    for(int count:List.of(1,20)) {
      var items=new ArrayList<Item>();
      for(int i=0;i<count;i++) items.add(plot(i,4,.00008));
      var id=drafts.save(save(items.toArray(Item[]::new))).id();
      var profile=drafts.options(id,1L).services().getFirst().id();
      var apps=items.stream().map(i->new Application(UUID.randomUUID(),i.id(),Source.CATALOG,profile,null,
          "Survey this building","","","","",List.of(),true,true,List.of(),List.of())).toList();
      drafts.save(new Save(id,1L,new Body(Step.SERVICES_READY,1,area,items,Map.of(),2,1L,apps,List.of(),List.of())));
      role("CUSTOMER");
      var start=new ChecklistDraftService.Command(2,UUID.randomUUID(),List.of(),null);
      long[] times=new long[20];
      long first=0;
      int firstSql=0;
      String token=null;
      for(int i=-1;i<20;i++) {
        statementCount=0;
        long begin=System.nanoTime();
        var preview=api.preview(id,start).getData();
        long elapsed=System.nanoTime()-begin;
        assertEquals(count,((List<?>)preview.body().get("checklists")).size());
        if(i<0) {first=elapsed;firstSql=statementCount;token=preview.confirmation();}
        else {
          times[i]=elapsed;
          assertEquals(token,preview.confirmation());
          if(budget==0) budget=statementCount;
          assertEquals(budget,statementCount,"Unexpected per-object SQL");
        }
      }
      Arrays.sort(times);
      assertEquals(count==1?budget+1:budget,firstSql);
      var write=new ChecklistDraftService.Command(2,start.operationId(),List.of(),token);
      when(user.getCurrentUserId()).thenReturn("foreign");
      assertThrows(ApiException.class,()->api.preview(id,start));
      assertThrows(ApiException.class,()->api.save(id,write));
      assertThrows(ApiException.class,()->api.history(id));
      when(user.getCurrentUserId()).thenReturn("test-admin");
      long begin=System.nanoTime();
      var saved=api.save(id,write).getData();
      System.out.printf(Locale.ROOT,"P417 db objects=%d first_sql=%d warm_sql=%d first_ms=%.2f p95_ms=%.2f save_ms=%.2f bytes=%d%n",
          count,firstSql,budget,first/1e6,times[18]/1e6,(System.nanoTime()-begin)/1e6,
          ScopeRepository.json(saved.body()).getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
      when(user.getCurrentUserId()).thenReturn("foreign");
      assertThrows(ApiException.class,()->api.read(id));
      when(user.getCurrentUserId()).thenReturn("test-admin");
      assertEquals(saved,api.read(id).getData());
      if("isolated".equals(System.getenv("ODMS_CHECKLIST_LOAD"))) {
        long[] saves=new long[20];
        long version=saved.version();
        int writes=0;
        for(int n=0;n<saves.length;n++) {
          var edited=List.of(new Choice(apps.getFirst().applicationId(),"GEN01",Selection.DEFAULT,null,
              null,null,"Inspection note "+n));
          var op=UUID.randomUUID();
          var check=api.preview(id,new ChecklistDraftService.Command(version,op,edited,null)).getData();
          statementCount=0;
          long t0=System.nanoTime();
          var result=api.save(id,new ChecklistDraftService.Command(version,op,edited,check.confirmation())).getData();
          saves[n]=System.nanoTime()-t0;
          writes=statementCount;
          assertEquals(++version,result.version());
        }
        Arrays.sort(saves);
        System.out.printf(Locale.ROOT,"P417 save objects=%d statements=%d samples=20 p95_ms=%.2f%n",count,writes,saves[18]/1e6);
      }
      if(count==20) {
        var beforeRetire=api.read(id).getData();
        db.update("""
            insert into service_checklist_object_rules(profile_id,code,revision,state,policy,actor_id)
            select profile_id,code,revision,'RETIRED',policy,'admin' from service_checklist_object_rules
            where profile_id=? and code='GEN01' and state='PUBLISHED'
            """,profile);
        assertThrows(ApiException.class,()->api.preview(id,new ChecklistDraftService.Command(
            beforeRetire.version(),UUID.randomUUID(),List.of(),null)));
        assertEquals(beforeRetire,api.read(id).getData());
      }
    }
  }

  private UUID snapshotFixture() throws Exception {
    var db=ctx.getBean(JdbcTemplate.class);
    db.execute("""
        alter table orders add column user_id varchar, add column service_model varchar, add column order_status varchar,
          add column version bigint,add column created_at timestamptz,add column checklist_revision bigint,
          add column start_time time,add column end_time time,add column data_retention_days int,add column address text,
          add column target_area geometry,add column point geometry,add column checklist_snapshot_at timestamptz;
        create table order_execution_plans(id varchar primary key,order_id varchar unique references orders,
          status varchar not null,revision bigint not null,version bigint not null,created_at timestamptz not null);
        create table order_checklist_revisions(id varchar primary key,order_id varchar references orders,revision bigint,
          actor_id varchar,change_summary text,created_at timestamptz,version bigint,payload_fingerprint text,unique(order_id,revision));
        create table order_checklist_items(id varchar primary key,order_id varchar references orders,checklist_revision bigint,
          content text,description_snapshot text,expected_outputs_snapshot text,display_order int,source_type text,source_checklist_id varchar,review_status text,evidence_policy_version int,
          minimum_evidence_count int,minimum_image_count int,minimum_video_count int,required_evidence_type text,created_at timestamptz,version bigint);
        update object_service_profiles set active=true where catalog_service_id='legacy';
        insert into service_checklist_object_rules(profile_id,code,revision,state,policy,actor_id)
        select id,'GEN01',1,'PUBLISHED','{"mode":"RECOMMENDED","count":{"min":1,"standard":2,"max":4}}','admin'
        from object_service_profiles where catalog_service_id='legacy';
        """);
    db.execute("""
        create table ai_execution_audits(id varchar primary key,trace_id varchar,user_id varchar,user_role varchar,
          model_code varchar,model_version varchar,prompt_version varchar,feature varchar,resource_id varchar,
          input_ref varchar,output_ref varchar,duration_ms int,http_status int,inference_device varchar,
          fallback_used boolean,validation_status varchar,security_decision varchar,human_review_status varchar,
          spans_json jsonb,version bigint,created_at timestamptz,updated_at timestamptz)
        """);
    for(String file:List.of("add_checklist_snapshots","project_checklist_snapshot","add_checklist_review","add_checklist_readiness"))
      db.execute(new org.springframework.core.io.ClassPathResource("seeddata/migrations/"+file+".sql")
          .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    var drafts=ctx.getBean(OrderDraftService.class);
    var api=ctx.getBean(ChecklistDraftController.class);
    var items=List.of(building(106.0015,new Answer(false,0)),building(106.002,new Answer(false,0)));
    var id=UUID.randomUUID();
    drafts.save(new Save(id,0L,new Body(Step.OBJECTS,1,area,items)));
    var reasons=Map.of(drafts.inspect(id,1,null,null,0).pairs().getFirst().signature(),"Independent structures");
    drafts.save(new Save(id,1L,new Body(Step.READY,1,area,items,reasons)));
    var serviceId=drafts.options(id,2L).services().getFirst().id();
    var apps=items.stream().map(i->new Application(UUID.randomUUID(),i.id(),Source.CATALOG,serviceId,null,
        "Survey this building","","","","",List.of(),true,true,List.of(),List.of())).toList();
    drafts.save(new Save(id,2L,new Body(Step.SERVICES_READY,1,area,items,reasons,2,1L,apps,List.of(),List.of())));
    role("CUSTOMER");
    return id;
  }

  @Test @Tag("draft-v2") @Tag("draft-v3") @Tag("snapshot-copy")
  @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="ODMS_TEST_JDBC_URL",matches=".*[/]odms[^/]*copy.*")
  void liveSubmission() throws Exception {
    var db=ctx.getBean(JdbcTemplate.class);
    var id=snapshotFixture();
    var api=ctx.getBean(ChecklistDraftController.class);
    var target=ctx.getBean(OrderDraftService.class).get(id).body().serviceApplications().getLast();
    var extra=new Request(UUID.randomUUID(),Kind.WORK,"Inspect entrance","Capture the entrance gate",null,
        Priority.NORMAL,2,null,null,List.of(),
        List.of(new Target(Level.SERVICE,target.objectId(),target.applicationId(),null,null,null)));
    for(int i=0;i<2;i++){
      var cmd=new ChecklistDraftService.Command(3+i,UUID.randomUUID(),List.of(),null,i>0,true,List.of(extra));
      api.save(id,new ChecklistDraftService.Command(cmd.version(),cmd.operationId(),List.of(),
          api.preview(id,cmd).getData().confirmation(),i>0,true,List.of(extra)));
    }
    db.execute("""
      alter table orders add column order_code text,add column preferred_date_from date,add column preferred_date_to date,
       add column site_contact_name text,add column site_contact_phone text,add column updated_at timestamptz,
       add column if not exists policy_version text,add column if not exists policy_content_hash text,
       add column if not exists policy_locale text,add column if not exists policy_accepted_by text,
       add column if not exists policy_accepted_at timestamptz,add column if not exists policy_snapshot text,
       add constraint odms_live_order check(id not like 'sandbox-%');
      create table roles(role_id uuid primary key,code text,is_active boolean);
      create table users(id varchar primary key,role_id uuid,is_active boolean);
      create table order_flight_area_reviews(id varchar primary key,order_id varchar unique,created_at timestamptz,version bigint,legal_review_status varchar);
      create table order_flight_compliance(id varchar primary key,order_id varchar unique,created_at timestamptz,version bigint,monitoring_relationship varchar,monitoring_authorization_confirmed boolean,updated_at timestamptz);
      insert into users values('test-admin',null,true);
      """);
    for(String file:List.of("add_order_workflows","add_order_workflow_operations","add_order_workflow_events",
        "add_order_file_rounds","add_order_preflight","add_order_submissions"))
      db.execute(new org.springframework.core.io.ClassPathResource("seeddata/migrations/"+file+".sql")
          .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    var actor=ctx.getBean(AuthenticatedUserResolver.class);
    var user=new com.ondemandmonitoring.user.domain.User();
    user.setId("test-admin");
    user.setRole(com.ondemandmonitoring.role.domain.Role.builder().code(com.ondemandmonitoring.role.enumeration.RoleCode.CUSTOMER).build());
    when(actor.getCurrentUser()).thenReturn(user);
    var env=new org.springframework.mock.env.MockEnvironment();
    for(var name:List.of("objects.scope-read","object-services.read","object-checklists","order-v2.files"))
      env.setProperty("odms."+name+"-enabled","true");
    env.setProperty("odms.order-v2.enabled","true");
    env.setProperty("odms.object-checklists.enabled","true");
    var flags=new com.ondemandmonitoring.order.workflow.WorkflowFeatures(env);
    var workflow=new com.ondemandmonitoring.order.workflow.OrderWorkflowService(db,actor,flags);
    var tx=ctx.getBean(org.springframework.transaction.support.TransactionTemplate.class);
    var files=new com.ondemandmonitoring.order.files.OrderFiles(db,actor,null,null,tx.getTransactionManager(),flags);
    var repo=ctx.getBean(OrderDraftRepository.class);
    var areas=ctx.getBean(MonitoringAreaService.class);
    var checks=new OrderPreflight(db,actor,ctx.getBean(ChecklistDraftService.class),ctx.getBean(DraftValidator.class),repo,service,areas,files);
    var policies=new com.ondemandmonitoring.order.policy.OrderPolicyService(java.time.Clock.systemUTC());
    var policy=policies.current();
    var consent=new com.ondemandmonitoring.order.policy.OrderPolicyReference(policy.version(),policy.contentHash(),"vi");
    var handler=new OrderSubmission(db,actor,checks,files,workflow,ctx.getBean(ScopeRepository.class),repo,service,areas,policies);
    java.util.function.LongConsumer review=v->tx.executeWithoutResult(t->{
      var c=checks.open(id,v).getData();
      var date=java.time.LocalDate.now().plusDays(5);
      var details=new OrderPreflight.Details(date,date,true,2,"Customer","0900000000","OWNER",false,java.time.LocalTime.of(7,0),java.time.LocalTime.of(11,0));
      var terms=Set.of("POLICY");
      var r=checks.preview(id,new OrderPreflight.Input(v,0,details,c.policy(),terms,null)).getData();
      assertTrue(checks.preview(id,new OrderPreflight.Input(v,1,details,c.policy(),terms,r.warningToken())).getData().ready());
    });
    review.accept(5);
    var outdated=new com.ondemandmonitoring.order.policy.OrderPolicyReference(policy.version(),"stale","vi");
    var invalid=new OrderSubmission.Submit(5,2,UUID.randomUUID(),null,false,outdated);
    assertThrows(ApiException.class,()->tx.execute(t->handler.submit(id,invalid)));
    var input=new OrderSubmission.Submit(5,2,UUID.randomUUID(),null,false,consent);
    tx.executeWithoutResult(t->{handler.submit(id,input);t.setRollbackOnly();});
    assertEquals(0,db.queryForObject("select count(*) from order_scope_heads",Integer.class));
    java.util.concurrent.Callable<OrderSubmission.Receipt> send=()->tx.execute(t->handler.submit(id,input).getData());
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
      var one=pool.submit(send);
      var two=pool.submit(send);
      assertEquals(one.get(),two.get());
    }
    var first=handler.receipt(id,input.operationId()).getData();
    var request=new ChecklistHistoryController(db).detail(first.orderId(),1).getData().requests().getFirst();
    var link=(Map<?,?>)((List<?>)request.get("targets")).getFirst();
    assertEquals(target.objectId().toString(),link.get("objectId"));
    assertEquals(target.applicationId().toString(),link.get("applicationId"));
    assertEquals(2,request.get("images"));
    assertEquals(policy.contentHash(),db.queryForObject("select policy_content_hash from orders where policy_locale='vi' and policy_accepted_by=user_id and policy_accepted_at is not null and policy_snapshot is not null",String.class));
    assertEquals(1,db.queryForObject("select count(*) from orders",Integer.class));
    assertEquals(1,db.queryForObject("select count(*) from order_execution_plans where status='DRAFT' and revision=0",Integer.class));
    var edit=tx.execute(t->handler.edit(first.orderId(),0).getData());
    review.accept(edit.version());
    var change=new OrderSubmission.Submit(edit.version(),2,UUID.randomUUID(),0L,true,consent);
    var second=tx.execute(t->handler.submit(id,change).getData());
    assertEquals(2,second.revision());
    assertNotEquals(first.scopeId(),second.scopeId());
    assertEquals(first,send.call());
    assertThrows(ApiException.class,()->tx.execute(t->handler.edit(first.orderId(),0)));
    assertEquals(2,db.queryForObject("select count(*) from order_submission_receipts",Integer.class));
    var again=tx.execute(t->handler.edit(first.orderId(),1).getData());
    review.accept(again.version());
    var stale=new OrderSubmission.Submit(again.version(),2,UUID.randomUUID(),1L,true,consent);
    db.update("insert into users values('claimed',null,true)");
    var start=new java.util.concurrent.CountDownLatch(1);
    try(var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
    var race=tx.execute(t->{
      db.queryForList("select id from orders where id=? for update",first.orderId());
      var concurrent=pool.submit(()->{
        start.countDown();
        return assertThrows(ApiException.class,()->tx.execute(st->handler.submit(id,stale)));
      });
      try {assertTrue(start.await(5,java.util.concurrent.TimeUnit.SECONDS));}
      catch(InterruptedException e){throw new AssertionError(e);}
      db.update("update orders set version=version+1,order_status='UNDER_REVIEW' where id=?",first.orderId());
      db.update("update order_workflows set workflow_version=workflow_version+1,stage='INITIAL_REVIEW',manager_id='claimed' where order_id=?",first.orderId());
      return concurrent;
    });
    assertEquals(com.ondemandmonitoring.common.exception.ErrorCode.CONCURRENT_UPDATE,
        race.get(10,java.util.concurrent.TimeUnit.SECONDS).getErrorCode());
    }
    assertEquals(second.scopeId(),ctx.getBean(ScopeRepository.class).head(first.orderId()));
    // The full offer projection is exercised by CheckOrderWorkflow. Isolate the submission
    // side here, with a live P4 checklist, actual consent, history and scope revisions.
    for(String flag:List.of("object-services.review","object-checklists.review","order-v2.review",
        "order-v2.confirmation","order-v2.proposal","order-v2.offer","order-v2.preflight",
        "order-v2.submit","order-v2.rework"))env.setProperty("odms."+flag+"-enabled","true");
    var liveFlags=new com.ondemandmonitoring.order.workflow.WorkflowFeatures(env);
    assertTrue(liveFlags.reworkEnabled());
    var revisionFlow=new com.ondemandmonitoring.order.workflow.OrderWorkflowService(db,actor,liveFlags);
    var resubmit=new OrderSubmission(db,actor,checks,files,revisionFlow,ctx.getBean(ScopeRepository.class),repo,service,areas,policies);
    tx.executeWithoutResult(t->{
      t.setRollbackOnly();
      db.execute("""
          create table order_scope_rework_results(offer_id uuid primary key,revision_id uuid);
          create table order_scope_rework_archives(offer_id uuid);
          create table order_scope_offers(id uuid primary key,order_id text,scope_id uuid);
          create table order_scope_offer_states(offer_id uuid primary key,state text,version bigint,closed_at timestamptz);
          create view odms_pending_rework as select p.order_id,p.id offer_id,s.draft_id,o.user_id customer_id
            from order_scope_offers p join order_submission_sources s using(order_id) join orders o on o.id=p.order_id;
          """);
      var offer=UUID.randomUUID();
      db.update("insert into order_scope_offers values(?,?,?)",offer,first.orderId(),second.scopeId());
      db.update("insert into order_scope_offer_states values(?,'OPEN',1,null)",offer);
      db.update("""
          update order_workflows set workflow_version=workflow_version+1,stage='WAITING_CUSTOMER_RESPONSE',
             request_kind='PROPOSAL',request_id=?,resume_stage='SCOPE_PREPARATION' where order_id=?
          """,offer,first.orderId());
      var command=new OrderSubmission.Submit(again.version(),2,UUID.randomUUID(),2L,true,consent);
      var submitted=resubmit.submit(id,command).getData();
      assertEquals(3,submitted.revision());
      assertEquals(submitted,resubmit.submit(id,command).getData());
      assertEquals(submitted.scopeId(),db.queryForObject("select revision_id from order_scope_rework_results where offer_id=?",UUID.class,offer));
      assertEquals("INITIAL_REVIEW",db.queryForObject("select stage from order_workflows where order_id=?",String.class,first.orderId()));
      assertEquals(1,db.queryForObject("select count(*) from order_execution_plans",Integer.class));
    });
  }

  @Test @Tag("draft-v2") @Tag("draft-v3") @Tag("snapshot-copy")
  @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="ODMS_TEST_JDBC_URL",matches=".*[/]odms[^/]*copy.*")
  void snapshotReplayAndHistory() throws Exception {
    var db=ctx.getBean(JdbcTemplate.class);
    var drafts=ctx.getBean(OrderDraftService.class);
    var api=ctx.getBean(ChecklistDraftController.class);
    var submit=ctx.getBean(ChecklistSnapshotSandbox.class);
    var id=snapshotFixture();
    var apps=drafts.get(id).body().serviceApplications();
    for(int i=0;i<3;i++) {
      var choices=i<2?List.<Choice>of():List.of(new Choice(apps.getFirst().applicationId(),"GEN01",Selection.SELECTED,null));
      var cmd=new ChecklistDraftService.Command(3+i,UUID.randomUUID(),choices,null,i>0,true);
      api.save(id,new ChecklistDraftService.Command(cmd.version(),cmd.operationId(),choices,
          api.preview(id,cmd).getData().confirmation(),i>0,true));
      if(i==0) continue;
      var input=new ChecklistSnapshotSandbox.Submit(4+i,UUID.randomUUID());
      if (i == 1) {
        db.execute("alter table orders add constraint odms_live_order check (id not like 'sandbox-%')");
        try {
          assertThrows(ApiException.class, () -> submit.submit(id,input));
          assertEquals(0, db.queryForObject("select count(*) from orders where id like 'sandbox-%'", Integer.class));
        } finally {
          db.execute("alter table orders drop constraint odms_live_order");
        }
      }
      var saved=submit.submit(id,input).getData();
      assertEquals(i,saved.revision());
      assertEquals(saved,submit.submit(id,input).getData());
      assertEquals(1,db.queryForObject("""
          select count(*) from order_execution_plans where order_id=? and status='DRAFT' and revision=0
          """,Integer.class,saved.orderId()));
      var reader=new ChecklistHistoryController(db);
      assertEquals(i,reader.history(saved.orderId()).getData().size());
      assertEquals(2,reader.detail(saved.orderId(),i).getData().items().size());
      assertEquals(2*(i-1),reader.detail(saved.orderId(),i).getData().lineage().size());
      var frozen=reader.detail(saved.orderId(),i).getData();
      verifyManagerReview(saved.orderId(),saved.scopeId());
      verifySuggestions(saved.orderId(),saved.scopeId());
      verifyTrial(saved.orderId(),saved.scopeId(),i);
      assertEquals(frozen,reader.detail(saved.orderId(),i).getData());
    }
    assertEquals(4,db.queryForObject("select count(*) from order_checklist_item_sources",Integer.class));
    assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->db.update(
        "update orders set checklist_revision=1 where checklist_model='OBJECT_BASED'"));
    db.update("insert into orders(id,service_model) values ('legacy-test','SINGLE_SERVICE')");
    db.update("""
        insert into order_checklist_items(id,order_id,checklist_revision,display_order,content,source_type)
        values ('old','legacy-test',1,0,'Old label','CUSTOMER_CUSTOM')
        """);
    var legacy=new ChecklistHistoryController(db).detail("legacy-test",1).getData();
    assertNull(legacy.scopeId());
    assertEquals("Old label",legacy.items().getFirst().get("title"));
    assertEquals(2,db.queryForObject("select count(distinct item_key) from order_checklist_items",Integer.class));
    assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->db.update(
        "update order_checklist_items set item_key=null"));
    assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->db.update(
        "insert into order_checklist_item_lineage select order_id,to_revision,to_id,from_revision,from_id,relation from order_checklist_item_lineage"));
  }

  private void verifySuggestions(String order,UUID scope) throws Exception {
    var db=ctx.getBean(JdbcTemplate.class);
    var api=ctx.getBean(ChecklistSuggestions.class);
    var mockProvider=ctx.getBean(ChecklistSuggestionProvider.class);
    var repo=ctx.getBean(ManagerChecklistReview.class);
    role("MANAGER");
    var review=repo.get(order,scope).getData();
    var key=review.targets().stream().filter(t->t.key().startsWith("ITEM:")).findFirst().orElseThrow().key();
    var request=new ChecklistSuggestions.Request(review.version(),key,1);
    role("CUSTOMER");
    assertThrows(AccessDeniedException.class,()->api.suggest(order,scope,request));
    role("MANAGER");
    assertThrows(AccessDeniedException.class,()->api.suggest("not-mine",scope,request));
    assertThrows(ApiException.class,()->api.suggest(order,UUID.randomUUID(),request));
    assertThrows(ApiException.class,()->api.suggest(order,scope,new ChecklistSuggestions.Request(0L,key,1)));
    assertThrows(ApiException.class,()->api.suggest(order,scope,new ChecklistSuggestions.Request(review.version(),"bad",1)));
    org.mockito.Mockito.reset(mockProvider);
    when(mockProvider.simulated()).thenReturn(true);
    when(mockProvider.model()).thenReturn("fixture");
    when(mockProvider.suggest(org.mockito.ArgumentMatchers.any())).thenAnswer(call->{
      ChecklistSuggestionProvider.Input input=call.getArgument(0);
      assertFalse(input.catalogTitles().isEmpty());
      var answer=new ChecklistSuggestionProvider.Mock().suggest(input);
      return new ChecklistSuggestionProvider.Reply(answer.content(),27,42);
    }).thenThrow(new java.net.http.HttpTimeoutException("timeout"))
      .thenReturn(new ChecklistSuggestionProvider.Reply("not trusted",null,null));
    var ok=api.suggest(order,scope,request).getData();
    assertEquals("OK",ok.status());
    assertNotNull(ok.output());
    assertEquals("TIMEOUT",api.suggest(order,scope,request).getData().status());
    assertEquals("INVALID",api.suggest(order,scope,request).getData().status());
    assertEquals(review,repo.get(order,scope).getData());
    assertEquals(3,db.queryForObject("select count(*) from ai_execution_audits where resource_id=? and human_review_status='PENDING'",
        Integer.class,scope.toString()));
    assertEquals("42",db.queryForObject("select output_ref::jsonb->>'outputTokens' from ai_execution_audits where resource_id=? and http_status=200",
        String.class,scope.toString()));
    assertEquals(0,db.queryForObject("select count(*) from ai_execution_audits a where a::text like '%not trusted%'",Integer.class));
    role("CUSTOMER");
  }

  private void verifyTrial(String order,UUID scope,int revision) {
    var trial=ctx.getBean(ChecklistReadiness.class);
    var review=ctx.getBean(ManagerChecklistReview.class);
    var empty=new ChecklistReadiness.Simulation(ChecklistReadiness.Survey.UNKNOWN,"",false,List.of());
    var initial=new ChecklistReadiness.Command(6,empty,null);
    assertThrows(AccessDeniedException.class,()->trial.check(order,scope,initial));
    role("MANAGER");
    var result=trial.check(order,scope,initial).getData();
    if("isolated".equals(System.getenv("ODMS_CHECKLIST_LOAD"))) {
      measureSql=true;
      long[] times=new long[20];
      for(int n=0;n<times.length;n++) {
        statementCount=0;
        long t0=System.nanoTime();
        var current=review.get(order,scope).getData();
        var readiness=trial.check(order,scope,initial).getData();
        times[n]=System.nanoTime()-t0;
        assertEquals(4,current.targets().size());
        assertEquals(result,readiness);
      }
      Arrays.sort(times);
      System.out.printf(Locale.ROOT,"P417 manager revision=%d statements=%d samples=20 p95_ms=%.2f%n",
          revision,statementCount,times[18]/1e6);
      measureSql=false;
    }
    assertEquals(17,result.checks().size());
    assertNull(result.token());
    assertThrows(ApiException.class,()->trial.check(order,scope,new ChecklistReadiness.Command(6,empty,"fake")));
    var rows=review.get(order,scope).getData().targets();
    long version=6;
    for(var row:rows) {
      var action=row.risk().equals("ADVICE")?ManagerChecklistReview.Action.ADVISE:ManagerChecklistReview.Action.ACCEPT;
      review.save(order,scope,new ManagerChecklistReview.Command(UUID.randomUUID(),version++,List.of(row.key()),
          action,"Reviewed","never export",List.of(),null));
    }
    assertThrows(ApiException.class,()->trial.check(order,scope,initial));
    var pending=trial.check(order,scope,new ChecklistReadiness.Command(version,empty,null)).getData();
    assertEquals(2,pending.approvals().size());
    assertTrue(pending.checks().stream().anyMatch(c->c.code()==ChecklistReadiness.Check.CONSENT && !c.passed()));
    var simulated=new ChecklistReadiness.Simulation(ChecklistReadiness.Survey.VISITED,"test visit",true,pending.approvals());
    var preview=trial.check(order,scope,new ChecklistReadiness.Command(version,simulated,null)).getData();
    assertNotNull(preview.token(),preview.checks().toString());
    var confirm=new ChecklistReadiness.Command(version,simulated,preview.token());
    var tamper=new ChecklistReadiness.Command(version,new ChecklistReadiness.Simulation(
        ChecklistReadiness.Survey.WAIVED,"waiver not enabled",true,pending.approvals()),preview.token());
    assertThrows(ApiException.class,()->trial.check(order,scope,tamper));
    var saved=trial.check(order,scope,confirm).getData();
    assertTrue(saved.checks().stream().allMatch(ChecklistReadiness.Condition::passed));
    assertEquals(2,saved.payload().work().size());
    assertEquals(saved.receipt(),trial.check(order,scope,confirm).getData().receipt());
    var reload=trial.check(order,scope,new ChecklistReadiness.Command(version,null,null)).getData();
    assertEquals(saved.receipt(),reload.receipt());
    assertEquals(simulated,reload.simulation());
    assertFalse(ScopeRepository.json(saved.payload()).contains("never export"));
    var db=ctx.getBean(JdbcTemplate.class);
    assertEquals(revision,db.queryForObject("select count(*) from order_checklist_trial_handoffs",Integer.class));
    assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
        ()->db.update("delete from order_checklist_trial_handoffs"));
    role("CUSTOMER");
  }

  private void verifyManagerReview(String order,UUID scope) {
    var api=ctx.getBean(ManagerChecklistReview.class);
    role("CUSTOMER");
    when(ctx.getBean(com.ondemandmonitoring.order.service.IOrderAuthorizationService.class)
        .canViewOrder(order)).thenReturn(true);
    assertThrows(AccessDeniedException.class,()->api.get(order,scope));
    role("MANAGER");
    var current=api.get(order,scope).getData();
    assertTrue(current.editable());
    assertThrows(AccessDeniedException.class,()->api.get("unauthorized",scope));
    var oldScopes=ctx.getBean(JdbcTemplate.class).queryForList(
        "select scope_revision_id from order_checklist_revisions where order_id=? and scope_revision_id<>?",
        UUID.class,order,scope);
    for(var oldScope:oldScopes) {
      assertFalse(api.get(order,oldScope).getData().editable());
      assertThrows(ApiException.class,()->api.save(order,oldScope,new ManagerChecklistReview.Command(
          UUID.randomUUID(),6L,List.of("other"),ManagerChecklistReview.Action.ACCEPT,null,null,null,null)));
    }
    var keys=current.targets().stream().filter(t->t.risk().equals("ADVICE")).map(ManagerChecklistReview.Target::key).toList();
    assertEquals(2,keys.size());
    var invalid=new ManagerChecklistReview.Command(UUID.randomUUID(),0L,keys,ManagerChecklistReview.Action.ACCEPT,
        "invalid","",List.of(),null);
    assertThrows(ApiException.class,()->api.save(order,scope,invalid));
    var one=List.of(keys.getFirst());
    var guidance=new com.ondemandmonitoring.order.domain.ChecklistGuidanceContent(
        "work",List.of("capture"),List.of("plan"),List.of("photo"));
    var output=new ManagerChecklistReview.Output(guidance,"sharp",null);
    var plan=new ManagerChecklistReview.Plan(ManagerChecklistReview.Kind.SPLIT,List.of(output,
        new ManagerChecklistReview.Output(guidance,"wide",null)),null);
    var command=new ManagerChecklistReview.Command(UUID.randomUUID(),0L,one,ManagerChecklistReview.Action.PROPOSE,
        "two views","private",List.of(ManagerChecklistReview.Field.SCOPE),plan);
    assertEquals(1,api.save(order,scope,command).getData().version());
    assertEquals(1,api.save(order,scope,command).getData().version());
    assertThrows(ApiException.class,()->api.save(order,scope,invalid));
    var confirm=new ManagerChecklistReview.Command(UUID.randomUUID(),1L,one,ManagerChecklistReview.Action.CONFIRM,
        null,null,null,null);
    var accepted=api.save(order,scope,confirm).getData();
    assertEquals(1L,accepted.targets().stream().filter(t->one.contains(t.key())).findFirst().orElseThrow()
        .decision().guidanceConfirmedVersion());
    var edit=new ManagerChecklistReview.Command(UUID.randomUUID(),2L,one,ManagerChecklistReview.Action.DRAFT,
        "update","",List.of(),plan);
    var revised=api.save(order,scope,edit).getData().targets().stream().filter(t->one.contains(t.key()))
        .findFirst().orElseThrow().decision();
    assertEquals(2,revised.guidanceVersion());
    assertNull(revised.guidanceConfirmedVersion());
    var advice=current.targets().stream().filter(t->one.contains(t.key())).findFirst().orElseThrow();
    var task=current.targets().stream().filter(t->t.key().startsWith("ITEM:") &&
        t.objectId().equals(advice.objectId())).findFirst().orElseThrow();
    var pair=List.of(task.key(),advice.key());
    var merged=new ManagerChecklistReview.Plan(ManagerChecklistReview.Kind.MERGE,List.of(output),null);
    api.save(order,scope,new ManagerChecklistReview.Command(UUID.randomUUID(),3L,pair,ManagerChecklistReview.Action.PROPOSE,
        "same outcome","",List.of(ManagerChecklistReview.Field.SCOPE),merged));
    var approved=api.save(order,scope,new ManagerChecklistReview.Command(UUID.randomUUID(),4L,pair,
        ManagerChecklistReview.Action.CONFIRM,null,null,null,null)).getData();
    assertEquals(1,approved.targets().stream().filter(t->t.decision()!=null &&
        t.decision().reviewStatus()==com.ondemandmonitoring.order.enums.ChecklistReviewStatus.DUPLICATE).count());
    assertThrows(ApiException.class,()->api.save(order,scope,new ManagerChecklistReview.Command(UUID.randomUUID(),
        5L,one,ManagerChecklistReview.Action.ADVISE,"partial","",null,null)));
    var reopened=api.save(order,scope,new ManagerChecklistReview.Command(UUID.randomUUID(),5L,pair,
        ManagerChecklistReview.Action.REOPEN,"Separate again","",null,null)).getData();
    assertEquals(2,reopened.targets().stream().filter(t->t.decision()!=null &&
        t.decision().members().size()==1 && t.decision().guidanceConfirmedVersion()==null).count());
    role("CUSTOMER");
  }

  @Test @Tag("draft-v2") @Tag("draft-v3") @Tag("checklist-bulk")
  void checklistBulkRequiresExactConfirmedGroupAndOneReceipt() {
    var db=ctx.getBean(JdbcTemplate.class);
    var drafts=ctx.getBean(OrderDraftService.class);
    var api=ctx.getBean(ChecklistDraftController.class);
    db.execute("""
        UPDATE object_service_profiles SET active=true WHERE catalog_service_id='legacy';
        INSERT INTO service_checklist_object_rules(profile_id,code,revision,state,policy,actor_id)
        SELECT id,'GEN01',1,'PUBLISHED','{"mode":"RECOMMENDED","count":{"min":1,"standard":2,"max":4}}','admin'
        FROM object_service_profiles WHERE catalog_service_id='legacy';
        """);
    var items=List.of(building(106.0015,new Answer(false,0)),building(106.002,new Answer(false,0)));
    var id=UUID.randomUUID();
    drafts.save(new Save(id,0L,new Body(Step.OBJECTS,1,area,items)));
    var reasons=Map.of(drafts.inspect(id,1,null,null,0).pairs().getFirst().signature(),"Independent structures");
    drafts.save(new Save(id,1L,new Body(Step.READY,1,area,items,reasons)));
    var service=drafts.options(id,2L).services().getFirst().id();
    var apps=items.stream().map(i->new Application(UUID.randomUUID(),i.id(),Source.CATALOG,service,null,
        "Survey this building","","","","",List.of(),true,true,List.of(),List.of())).toList();
    drafts.save(new Save(id,2L,new Body(Step.SERVICES_READY,1,area,items,reasons,2,1L,apps,List.of(),List.of())));
    role("CUSTOMER");
    var a=apps.getFirst().applicationId();
    var b=apps.getLast().applicationId();
    var choices=List.of(new Choice(a,"GEN01",Selection.DEFAULT,"Independent",
        List.of(new com.ondemandmonitoring.order.objectservice.EvidencePlan.Input("MAIN",null,3,null,null,null)),null,"Exterior view"));
    var start=new ChecklistDraftService.Command(3,UUID.randomUUID(),choices,null);
    var original=api.save(id,new ChecklistDraftService.Command(3,start.operationId(),choices,
        api.preview(id,start).getData().confirmation())).getData();
    java.util.function.BiFunction<ChecklistBulk.Spec,String,ChecklistDraftService.Command> command=(spec,proof)->
        new ChecklistDraftService.Command(4,id,List.of(),proof,false,false,null,null,null,
            new ChecklistDraftService.Action(ChecklistDraftService.Mode.BULK,ChecklistDraftService.Part.CHOICES,
                null,null,null,null,false,null,spec));
    var fields=Set.of(ChecklistBulk.Field.EVIDENCE,ChecklistBulk.Field.NOTES);
    var mixed=new ChecklistBulk.Spec("GEN01",a,List.of(b,UUID.randomUUID()),fields,null,"BUILDING",service,true,false);
    var blocked=api.preview(id,command.apply(mixed,null)).getData();
    assertNull(blocked.confirmation());
    assertEquals(ChecklistBulk.Status.OUT_OF_SCOPE,blocked.bulkResults().getLast().status());
    assertThrows(ApiException.class,()->api.save(id,command.apply(mixed,null)));
    var copy=new ChecklistBulk.Spec("GEN01",a,List.of(b),fields,null,null,null,null,false);
    var checked=api.preview(id,command.apply(copy,null)).getData();
    assertNotNull(checked.confirmation());
    assertEquals(original,api.read(id).getData());
    var both=new ChecklistBulk.Spec("GEN01",null,List.of(a,b),Set.of(ChecklistBulk.Field.SELECTION),
        Selection.SELECTED,null,null,null,false);
    assertThrows(ApiException.class,()->api.save(id,command.apply(both,checked.confirmation())));
    var together=command.apply(both,api.preview(id,command.apply(both,null)).getData().confirmation());
    db.execute("alter table order_drafts add constraint simulate_bulk_failure check(version<5) not valid");
    assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->api.save(id,together));
    db.execute("alter table order_drafts drop constraint simulate_bulk_failure");
    assertEquals(original,api.read(id).getData());
    assertTrue(api.history(id).getData().isEmpty());
    var confirmed=command.apply(copy,checked.confirmation());
    var saved=api.save(id,confirmed).getData();
    assertEquals(5,saved.version());
    assertEquals(saved,api.save(id,confirmed).getData());
    assertEquals("BULK",api.history(id).getData().getFirst().operation());
    var updated=Arrays.asList(new com.fasterxml.jackson.databind.ObjectMapper().convertValue(saved.body().get("choices"),Choice[].class));
    var target=updated.stream().filter(c->c.applicationId().equals(b)).findFirst().orElseThrow();
    assertNull(target.splitReason());
    assertEquals("Exterior view",target.notes());
    assertEquals(3,target.evidence().getFirst().images());
    assertEquals(original.body().get("serviceApplications"),saved.body().get("serviceApplications"));
    assertEquals(1,db.queryForObject("select count(*) from checklist_change_receipts where operation_id=?",Integer.class,id));
  }

  @Test @Tag("draft-v2") @Tag("draft-v3")
  void explicitUpgradeReplayNoOpAndConcurrentTabs() throws Exception {
    var db=ctx.getBean(JdbcTemplate.class);
    var drafts=ctx.getBean(OrderDraftService.class);
    var api=ctx.getBean(ChecklistDraftController.class);
    db.execute("""
        UPDATE object_service_profiles SET active=true WHERE catalog_service_id='legacy';
        INSERT INTO service_checklist_object_rules(profile_id,code,revision,state,policy,actor_id)
        SELECT id,'GEN01',1,'PUBLISHED','{"mode":"RECOMMENDED","count":{"min":1,"standard":2,"max":4}}','admin'
        FROM object_service_profiles WHERE catalog_service_id='legacy';
        """);
    var id=drafts.save(save(whole)).id();
    var app=selection(UUID.randomUUID(),drafts.options(id,1L).byType().get("WHOLE_AREA").getFirst().serviceId(),"");
    var body=new Body(Step.SERVICES_READY,1,area,List.of(whole),Map.of(),2,1L,List.of(app),List.of(),List.of());
    drafts.save(new Save(id,1L,body));
    var start=new ChecklistDraftService.Command(2,UUID.randomUUID(),List.of(),null);
    assertThrows(AccessDeniedException.class,()->api.preview(id,start));
    role("CUSTOMER");
    var token=api.preview(id,start).getData().confirmation();
    assertEquals(2,drafts.get(id).version());
    var upgrade=new ChecklistDraftService.Command(2,start.operationId(),List.of(),token);
    var v3=api.save(id,upgrade).getData();
    assertEquals(3,v3.version());
    assertEquals(v3,api.save(id,upgrade).getData());
    assertEquals(v3,api.read(id).getData());
    var off=new ChecklistDraftService.Action(ChecklistDraftService.Mode.BULK,ChecklistDraftService.Part.CHOICES,
        null,null,null,null,false,null,new ChecklistBulk.Spec("GEN01",null,List.of(app.applicationId()),
        Set.of(ChecklistBulk.Field.SELECTION),Selection.SELECTED,null,null,null,false));
    assertThrows(ApiException.class,()->api.preview(id,new ChecklistDraftService.Command(
        3,UUID.randomUUID(),List.of(),null,false,false,null,null,null,off)));
    assertThrows(ApiException.class,()->api.save(id,start));
    assertThrows(ApiException.class,()->drafts.save(new Save(id,3L,body)));
    var noop=new ChecklistDraftService.Command(3,UUID.randomUUID(),List.of(),null);
    var same=new ChecklistDraftService.Command(3,noop.operationId(),List.of(),api.preview(id,noop).getData().confirmation());
    assertEquals(3,api.save(id,same).getData().version());
    var edit=new com.ondemandmonitoring.order.objectservice.ChecklistPreview.Choice(app.applicationId(),"GEN01",
        com.ondemandmonitoring.order.objectservice.ChecklistContract.Selection.DESELECTED,null);
    var change=new ChecklistDraftService.Command(3,UUID.randomUUID(),List.of(edit),null);
    var next=new ChecklistDraftService.Command(3,change.operationId(),change.choices(),api.preview(id,change).getData().confirmation());
    assertEquals(4,api.save(id,next).getData().version());
    assertThrows(ApiException.class,()->api.save(id,same));
    assertEquals(2,db.queryForObject("select count(*) from order_draft_recovery_points where draft_id=?",Integer.class,id));
    var input=new com.ondemandmonitoring.order.objectservice.EvidencePlan.Input("MAIN",null,2,null,null,null);
    var selected=new com.ondemandmonitoring.order.objectservice.ChecklistPreview.Choice(app.applicationId(),
        "GEN01",com.ondemandmonitoring.order.objectservice.ChecklistContract.Selection.DEFAULT,null,List.of(input));
    var explicit=new ChecklistDraftService.Command(4,UUID.randomUUID(),List.of(selected),null);
    var proof=api.preview(id,explicit).getData().confirmation();
    api.save(id,new ChecklistDraftService.Command(4,explicit.operationId(),explicit.choices(),proof));
    assertEquals("CUSTOMER_SET",db.queryForObject("""
        select body#>>'{checklists,0,overrides,imageCount,intent}' from order_drafts where id=?
        """,String.class,id));
    assertEquals(v3.body().get("baseline"),api.read(id).getData().body().get("baseline"));
    assertEquals(3,drafts.list().getFirst().schemaVersion());
    var done=new ChecklistDraftService.Command(5,UUID.randomUUID(),explicit.choices(),null,true,false);
    var readyToken=api.preview(id,done).getData().confirmation();
    var ready=api.save(id,new ChecklistDraftService.Command(5,done.operationId(),done.choices(),readyToken,true,false));
    assertEquals("CHECKLISTS_READY",ready.getData().body().get("step"));
    ctx.getBean(org.springframework.transaction.support.TransactionTemplate.class).executeWithoutResult(tx->{
      tx.setRollbackOnly();
      db.execute("""
          alter table orders add column user_id text,add column order_status text,add column version bigint,
            add column preferred_date_from date,add column preferred_date_to date,add column target_area geometry;
          create table order_file_rounds(id uuid primary key,draft_id uuid);
          create table order_file_items(round_id uuid,item_id uuid,primary key(round_id,item_id));
          create table order_file_links(round_id uuid,item_id uuid,file_id uuid);
          create table order_submission_sources(order_id text,draft_id uuid);
          create table order_workflows(order_id text,stage text);
          """);
      try {
        db.execute(java.nio.file.Files.readString(java.nio.file.Path.of(
            "src/main/resources/seeddata/migrations/add_order_preflight.sql")));
      } catch(java.io.IOException e){ throw new AssertionError(e); }
      var files=mock(com.ondemandmonitoring.order.files.OrderFiles.class);
      doAnswer(call->{
        UUID round=call.getArgument(0);
        Map<UUID,Boolean> slots=call.getArgument(6);
        db.update("insert into order_file_rounds values(?,?)",round,id);
        assertEquals(2,slots.size());
        for(var slot:slots.keySet()) db.update("insert into order_file_items values(?,?)",round,slot);
        return null;
      }).when(files).provision(any(),eq("DRAFT"),eq(id),isNull(),isNull(),isNull(),anyMap());
      var review=new OrderPreflight(db,ctx.getBean(AuthenticatedUserResolver.class),ctx.getBean(ChecklistDraftService.class),
          ctx.getBean(DraftValidator.class),ctx.getBean(OrderDraftRepository.class),service,
          ctx.getBean(MonitoringAreaService.class),files);
      long version=ready.getData().version();
      var first=review.open(id,version).getData();
      assertNull(first.permitItem());
      assertNotNull(first.referenceItem());
      assertEquals(List.of("POLICY"),first.terms().stream().map(OrderPreflight.Commitment::code).toList());
      assertEquals(first,review.open(id,version).getData());
      assertThrows(ApiException.class,()->review.open(id,version-1));
      var date=java.time.LocalDate.now().plusDays(4);
      var invalid=new OrderPreflight.Details(date,date,true,null,"","x","AUTHORIZED",false,java.time.LocalTime.of(7,0),java.time.LocalTime.of(11,0));
      var failed=review.preview(id,new OrderPreflight.Input(version,0,invalid,first.policy(),Set.of(),null)).getData();
      assertTrue(failed.errors().containsAll(List.of("noticeHours","contact","phone","documents","POLICY")));
      assertEquals(0,db.queryForObject("select count(*) from orders",Integer.class));
      db.update("""
          insert into orders values('similar','test-admin','PENDING',0,?,?,ST_SetSRID(ST_GeomFromGeoJSON(?),4326))
          """,date,date,ScopeRepository.json(area.coverageArea()));
      var valid=new OrderPreflight.Details(date,date,true,2,"Demo","0900000000","OWNER",true,java.time.LocalTime.of(7,0),java.time.LocalTime.of(11,0));
      var terms=Set.of("POLICY");
      var warned=review.preview(id,new OrderPreflight.Input(version,1,valid,first.policy(),terms,null)).getData();
      assertTrue(warned.warnings().contains("DUPLICATE"));
      assertFalse(warned.ready());
      var check=new OrderPreflight.Input(version,2,valid,first.policy(),terms,warned.warningToken());
      assertTrue(review.preview(id,check).getData().ready());
      assertThrows(ApiException.class,()->review.preview(id,check));
      db.update("update orders set user_id='other-customer' where id='similar'");
      var uncertain=new OrderPreflight.Details(date,date,false,null,"Demo","0900000000","UNKNOWN",false,java.time.LocalTime.of(7,0),java.time.LocalTime.of(11,0));
      var advice=review.preview(id,new OrderPreflight.Input(version,3,uncertain,first.policy(),terms,warned.warningToken())).getData();
      assertTrue(advice.advice());
      assertFalse(advice.ready());
      assertTrue(advice.warnings().contains("ACCESS"));
      assertFalse(advice.warnings().contains("DUPLICATE"));
      assertTrue(review.preview(id,new OrderPreflight.Input(version,4,uncertain,first.policy(),terms,advice.warningToken())).getData().ready());
      assertEquals(1,db.queryForObject("select count(*) from orders",Integer.class));
    });
    assertEquals(ready.getData(),api.read(id).getData());
    var work=new Request(UUID.randomUUID(),Kind.WORK,"Kiểm tra mái","Ghi hình phần mái bị hư",null,
        Priority.HIGH,null,null,null,List.of(Field.IMAGES),
        List.of(new Target(Level.SERVICE,whole.id(),app.applicationId(),null,null,null)));
    var submit=new ChecklistDraftService.Command(6,UUID.randomUUID(),done.choices(),null,false,false,List.of(work));
    var tokenWork=api.preview(id,submit).getData().confirmation();
    assertThrows(ApiException.class,()->api.save(id,new ChecklistDraftService.Command(6,submit.operationId(),
        done.choices(),tokenWork,false,false,List.of())));
    var saveWork=new ChecklistDraftService.Command(6,submit.operationId(),done.choices(),tokenWork,false,false,List.of(work));
    var savedWork=api.save(id,saveWork).getData();
    assertEquals(savedWork,api.save(id,saveWork).getData());
    assertEquals("CHECKLISTS",savedWork.body().get("step"));
    var reopened=api.read(id).getData();
    var original=new ObjectMapper().valueToTree(reopened.body()).path("checklistRequests").get(0);
    assertEquals("REQUESTED",original.path("adviceStatus").asText());
    assertTrue(original.path("original").get("images").isNull());
    var oldClient=new ChecklistDraftService.Command(7,UUID.randomUUID(),done.choices(),null);
    assertEquals(reopened.body().get("checklistRequests"),api.preview(id,oldClient).getData().body().get("checklistRequests"));
    var link=new ChecklistPois.Link(app.applicationId(),"GEN01",Role.REQUIRED,ChecklistPois.Sharing.SHARED);
    var coord=List.of(List.of(106.001,10.0005));
    var lower=new Poi(UUID.randomUUID(),whole.id(),ChecklistPois.Kind.POINT,coord,"Roof","1","East",List.of(link));
    var upper=new Poi(UUID.randomUUID(),whole.id(),ChecklistPois.Kind.POINT,coord,"Roof","2","East",List.of(link));
    var command=new ChecklistDraftService.Command(7,UUID.randomUUID(),done.choices(),null,false,false,null,List.of(lower,upper));
    var shown=api.preview(id,command).getData();
    var savedPoi=api.save(id,new ChecklistDraftService.Command(7,command.operationId(),done.choices(),
        shown.confirmation(),false,false,null,command.pois())).getData();
    assertEquals(2,((List<?>)savedPoi.body().get("pois")).size());
    assertEquals(2,new ObjectMapper().valueToTree(savedPoi.body()).path("checklists").get(0).path("poiRequirements").size());
    assertEquals(savedPoi,api.read(id).getData());
    var untouched=api.preview(id,new ChecklistDraftService.Command(8,UUID.randomUUID(),done.choices(),null)).getData();
    assertEquals(savedPoi.body().get("pois"),untouched.body().get("pois"));
    var outside=new Poi(upper.id(),whole.id(),upper.kind(),List.of(List.of(106.1,10.1)),"","","",upper.links());
    assertThrows(ApiException.class,()->api.preview(id,new ChecklistDraftService.Command(8,UUID.randomUUID(),
        done.choices(),null,false,false,null,List.of(outside))));
    assertEquals(savedPoi,api.read(id).getData());
    when(ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId()).thenReturn("another");
    assertThrows(ApiException.class,()->api.read(id));
    when(ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId()).thenReturn(
        db.queryForObject("select user_id from order_drafts where id=?",String.class,id));
    var refs=ctx.getBean(DraftReferenceController.class);
    var storage=ctx.getBean(IMediaObjectStorage.class);
    var memory=new HashMap<String,byte[]>();
    doAnswer(inv->{memory.put(inv.getArgument(1),inv.<java.io.InputStream>getArgument(4).readAllBytes());return null;})
        .when(storage).put(eq("test-bucket"),anyString(),eq("image/jpeg"),anyLong(),any(),anyString());
    when(storage.inspect(anyString(),anyString())).thenAnswer(inv->new IMediaObjectStorage.StoredObjectInfo(
        (long)memory.get(inv.getArgument(1)).length,"image/jpeg",Map.of()));
    when(storage.open(anyString(),anyString())).thenAnswer(inv->new IMediaObjectStorage.StoredObjectStream(
        new java.io.ByteArrayInputStream(memory.get(inv.getArgument(1))),null,"image/jpeg"));
    var raw=new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(12,8,1),"jpg",raw);
    var jpg=new MockMultipartFile("file","original.jpg","image/jpeg",raw.toByteArray());
    db.update("update order_service_settings set allow_photos=true");
    var fid=refs.upload(id,whole.id(),UUID.randomUUID(),jpg).getData();
    assertTrue(refs.view(id,fid).getBody().length>0);
    assertTrue(memory.keySet().stream().allMatch(k->k.startsWith("orders/staging/drafts/")));
    var links=List.of(new ChecklistPhotos.Link(whole.id(),app.applicationId(),"GEN01",null,null,ChecklistPhotos.Purpose.IDENTITY),
        new ChecklistPhotos.Link(whole.id(),null,null,lower.id(),null,ChecklistPhotos.Purpose.ISSUE),
        new ChecklistPhotos.Link(whole.id(),null,null,null,work.requestId(),ChecklistPhotos.Purpose.EXPECTED));
    var mark=new ChecklistPhotos.Mark(ChecklistPhotos.Kind.BOX,.1,.2,.6,.7,"roof");
    var shared=new ChecklistPhotos.Photo(fid,links,List.of(mark));
    java.util.function.BiFunction<Long,List<ChecklistPhotos.Photo>,ChecklistDraftService.View> writePhotos=(version,photos)->{
      var cmd=new ChecklistDraftService.Command(version,UUID.randomUUID(),done.choices(),null,false,false,null,null,photos);
      var proofPhoto=api.preview(id,cmd).getData().confirmation();
      return api.save(id,new ChecklistDraftService.Command(version,cmd.operationId(),done.choices(),proofPhoto,
          false,false,null,null,photos)).getData();
    };
    assertThrows(ApiException.class,()->writePhotos.apply(8L,List.of(new ChecklistPhotos.Photo(UUID.randomUUID(),links,List.of()))));
    assertThrows(ApiException.class,()->writePhotos.apply(8L,List.of(new ChecklistPhotos.Photo(fid,links,List.of(
        new ChecklistPhotos.Mark(ChecklistPhotos.Kind.PIN,1.1,.2,null,null,null))))));
    var linked=writePhotos.apply(8L,List.of(shared));
    assertEquals(List.of(fid.toString()),linked.body().get("photoFileIds"));
    assertEquals(linked,api.read(id).getData());
    var partial=writePhotos.apply(9L,List.of(new ChecklistPhotos.Photo(fid,links.subList(1,3),List.of(mark))));
    assertEquals(linked.body().get("photoFileIds"),partial.body().get("photoFileIds"));
    assertTrue(refs.view(id,fid).getBody().length>0);
    var owner=ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId();
    when(ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId()).thenReturn("another");
    assertThrows(ApiException.class,()->refs.view(id,fid));
    assertThrows(ApiException.class,()->refs.upload(id,whole.id(),UUID.randomUUID(),jpg));
    when(ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId()).thenReturn(owner);
    writePhotos.apply(10L,List.of());
    assertThrows(ApiException.class,()->refs.view(id,fid));
    assertEquals("DETACHED",db.queryForObject("select status from order_draft_references where file_id=?",String.class,fid));
    assertTrue(db.queryForObject("select exists(select from order_draft_recovery_files where file_id=?)",Boolean.class,fid));
    var point=api.history(id).getData().getFirst();
    assertEquals(10,point.version());
    when(ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId()).thenReturn("another");
    assertThrows(ApiException.class,()->api.history(id));
    when(ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId()).thenReturn(owner);
    var restore=new ChecklistDraftService.Action(ChecklistDraftService.Mode.RESTORE,
        ChecklistDraftService.Part.PHOTOS,point.id(),null,null,null,false);
    java.util.function.Function<ChecklistDraftService.Action,ChecklistDraftService.Command> review=action->{
      var v=api.read(id).getData().version();
      var op=UUID.randomUUID();
      var cmd=new ChecklistDraftService.Command(v,op,List.of(),null,false,false,null,null,null,action);
      var proof2=api.preview(id,cmd).getData().confirmation();
      return new ChecklistDraftService.Command(v,op,List.of(),proof2,false,false,null,null,null,action);
    };
    var recover=review.apply(restore);
    assertEquals(11,api.read(id).getData().version());
    assertThrows(ApiException.class,()->refs.view(id,fid));
    db.execute("alter table order_drafts add constraint simulate_failure check(version<12) not valid");
    assertThrows(org.springframework.dao.DataIntegrityViolationException.class,()->api.save(id,recover));
    db.execute("alter table order_drafts drop constraint simulate_failure");
    assertEquals(point.id(),api.history(id).getData().getFirst().id());
    assertThrows(ApiException.class,()->refs.view(id,fid));
    var restored=api.save(id,recover).getData();
    assertEquals(12,restored.version());
    assertEquals(partial.body().get("checklistPhotos"),restored.body().get("checklistPhotos"));
    assertEquals(restored,api.save(id,recover).getData());
    assertTrue(refs.view(id,fid).getBody().length>0);
    var reset=new ChecklistDraftService.Action(ChecklistDraftService.Mode.RESET,
        ChecklistDraftService.Part.CHOICES,null,whole.id(),null,null,false);
    var resetView=api.save(id,review.apply(reset)).getData();
    assertEquals(List.of(),resetView.body().get("choices"));
    assertEquals(restored.body().get("pois"),resetView.body().get("pois"));
    assertThrows(ApiException.class,()->api.save(id,recover));
    java.util.function.Function<ChecklistDraftService.Filter,ChecklistDraftService.Action> filterAction=filter->
        new ChecklistDraftService.Action(ChecklistDraftService.Mode.SCOPE,ChecklistDraftService.Part.ALL,
            null,null,null,null,false,filter);
    var full=new ChecklistDraftService.Filter(List.of(),null);
    var pause=new ChecklistDraftService.Filter(List.of(app.applicationId()),null);
    var narrow=new ChecklistDraftService.Filter(List.of(),List.of(
        List.of(106d,10d),List.of(106.001,10d),List.of(106.001,10.001),List.of(106d,10.001)));
    for(var filter:List.of(pause,narrow)) {
      var held=api.save(id,review.apply(filterAction.apply(filter))).getData();
      assertEquals(List.of(app.applicationId().toString()),held.body().get("suspendedApplications"));
      assertEquals(List.of(),held.body().get("checklists"));
      assertEquals(resetView.body().get("checklistPhotos"),held.body().get("checklistPhotos"));
      var invalid=new ChecklistDraftService.Command(held.version(),UUID.randomUUID(),List.of(),null,true,true);
      assertThrows(ApiException.class,()->api.preview(id,invalid));
      var resumed=api.save(id,review.apply(filterAction.apply(full))).getData();
      assertEquals(resetView.body(),resumed.body());
    }
    assertThrows(ApiException.class,()->review.apply(filterAction.apply(
        new ChecklistDraftService.Filter(List.of(UUID.randomUUID()),null))));
    for(int i=0;i<10;i++) api.save(id,review.apply(restore));
    var history=api.history(id).getData();
    assertEquals(10,history.stream().filter(p->!p.compact()).count());
    assertTrue(history.stream().anyMatch(p->p.compact() && p.id().equals(point.id())));
    var refresh=new ChecklistDraftService.Action(ChecklistDraftService.Mode.REFRESH,
        ChecklistDraftService.Part.ALL,null,null,null,null,false);
    var outdated=review.apply(refresh);
    db.update("update monitoring_object_settings set version=version+1");
    assertThrows(ApiException.class,()->api.save(id,outdated));
    api.save(id,review.apply(refresh));
    var expired=review.apply(restore);
    db.update("update order_draft_recovery_points set created_at=now()-interval '25 hours',expires_at=now()-interval '1 hour' where point_id=?",point.id());
    assertThrows(ApiException.class,()->api.save(id,expired));
    db.update("update checklist_change_receipts set expires_at=now()-interval '1 hour' where draft_id=?",id);
    ctx.getBean(DraftReferenceCleanup.class).sweep();
    assertEquals(0,db.queryForObject("select count(*) from checklist_change_receipts where draft_id=?",Integer.class,id));
    assertEquals(0,db.queryForObject("select count(*) from order_draft_recovery_files where point_id=?",Integer.class,point.id()));
    verify(storage,never()).delete(anyString(),anyString());
  }

  private com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application selection(
      UUID id, UUID service, String reason) {
    return new com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application(
        id,whole.id(),com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Source.CATALOG,
        service,null,reason,"","","","",List.of(),true,true,List.of(),List.of());
  }

  @Test
  @Tag("draft-v2")
  void v2HttpRoundTripAndLegacySubmitGuard() throws Exception {
    var omitted=ScopeRepository.json(whole).replace("\"aggregate\":false,","");
    assertFalse(omitted.contains("\"aggregate\""));
    assertFalse(ScopeRepository.JSON.readValue(omitted, Item.class).aggregate());
    role("CUSTOMER");
    var drafts = ctx.getBean(OrderDraftService.class);
    var api = ctx.getBean(OrderDraftController.class);
    var mvc = MockMvcBuilders.standaloneSetup(api).setControllerAdvice(new GlobalExceptionHandler()).build();
    var original = drafts.save(save(whole));
    var mapper = new ObjectMapper();
    var v2 = new Body(Step.READY,1,area,List.of(whole),Map.of(),2,1L,List.of(),List.of(),List.of());
    String path = "/api/order-drafts";
    String payload = mapper.writeValueAsString(new Save(original.id(),1L,v2));
    mvc.perform(post(path).contentType("application/json").content(payload))
        .andExpect(status().isOk()).andExpect(jsonPath("$.data.version").value(2))
        .andExpect(jsonPath("$.data.body.schemaVersion").value(2));
    mvc.perform(get(path+"/"+original.id())).andExpect(status().isOk())
        .andExpect(jsonPath("$.data.body.serviceApplications").isArray());
    mvc.perform(post(path).contentType("application/json").content(payload))
        .andExpect(status().isConflict());
    var create = com.ondemandmonitoring.order.dto.request.OrderCreateRequest.builder()
        .address("Test").serviceId("s").coverageArea(square(106.003)).build();
    assertThrows(ApiException.class,()->ctx.getBean(ScopeSubmission.class)
        .submit(original.id(),2L,UUID.randomUUID(),create));
    verifyNoInteractions(ctx.getBean(com.ondemandmonitoring.order.service.IOrderService.class));
    assertEquals(2,drafts.get(original.id()).version());
  }

  @Test
  @Tag("draft-v2")
  void previewAndRestoreOsmConversion() {
    var drafts=ctx.getBean(OrderDraftService.class);
    var repo=ctx.getBean(OrderDraftRepository.class);
    var id=UUID.randomUUID();
    var body=new Body(Step.OBJECTS,1,area,List.of(),Map.of(),2,1L,List.of(),List.of(),List.of());
    drafts.save(new Save(id,0L,body));
    var suggestion=new OsmFeatures.Suggestion("way/123","BUILDING","Tower",square(106.001),
        100,100,100,"INSIDE",Map.of(),null);
    var saved=drafts.select(id,1,suggestion,java.time.Instant.now(),false, false);
    var object=saved.body().objects().getFirst().id();
    var before=repo.origins(id).get(object);
    var preview=drafts.preview(id,new DraftRecovery.Change(2,DraftRecovery.Operation.CHANGE,
        saved.body(),object,null,null));
    assertEquals("CONVERT",preview.operationType());
    assertEquals(before,repo.origins(id).get(object));
    drafts.apply(id,new DraftRecovery.Change(2,DraftRecovery.Operation.CHANGE,saved.body(),object,
        UUID.randomUUID(),preview.confirmation()));
    assertFalse(repo.origins(id).get(object).osm());
    assertEquals(4,restore(drafts,id).version());
    assertEquals(before,repo.origins(id).get(object));
  }

  @Test
  @Tag("draft-v2")
  void concurrentConfirmationsHaveOneWinner() throws Exception {
    var drafts=ctx.getBean(OrderDraftService.class);
    var id=UUID.randomUUID();
    var body=new Body(Step.OBJECTS,1,area,List.of(whole),Map.of(),2,1L,List.of(),List.of(),List.of());
    drafts.save(new Save(id,0L,body));
    var empty=body.withObjects(Step.OBJECTS,List.of(),Map.of());
    var impact=drafts.preview(id,new DraftRecovery.Change(1,DraftRecovery.Operation.CHANGE,empty,null,null,null));
    var gate=new java.util.concurrent.CyclicBarrier(2);
    java.util.concurrent.Callable<Boolean> confirm=()->{
      gate.await(10,java.util.concurrent.TimeUnit.SECONDS);
      try {
        drafts.apply(id,new DraftRecovery.Change(1,DraftRecovery.Operation.CHANGE,empty,null,
            UUID.randomUUID(),impact.confirmation()));
        return true;
      } catch(ApiException conflict) {
        return false;
      }
    };
    try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var a=pool.submit(confirm);
      var b=pool.submit(confirm);
      assertNotEquals(a.get(15,java.util.concurrent.TimeUnit.SECONDS),b.get(15,java.util.concurrent.TimeUnit.SECONDS));
    }
    assertEquals(2,drafts.get(id).version());
    assertEquals(body,restore(drafts,id).body());
  }

  @Test
  @Tag("draft-v2")
  void osmAndReadOnlyRollback() {
    var drafts = ctx.getBean(OrderDraftService.class);
    var id = UUID.randomUUID();
    var request = new com.ondemandmonitoring.order.objectservice.ObjectServiceContract.CustomRequest(
        UUID.randomUUID(),"Survey","Customer survey request","","",List.of());
    var v2 = new Body(Step.OBJECTS,1,area,List.of(),Map.of(),2,1L,List.of(),List.of(request),List.of());
    drafts.save(new Save(id,0L,v2));
    var suggestion = new OsmFeatures.Suggestion("way/123","BUILDING","Tower",square(106.001),
        100,100,100,"INSIDE",Map.of(),null);
    var updated = drafts.select(id,1,suggestion,java.time.Instant.now(),false, false);
    assertEquals(List.of(request),updated.body().customServiceRequests());
    var object = updated.body().objects().getFirst();
    assertTrue(ctx.getBean(OrderDraftRepository.class).origins(id).get(object.id()).osm());
    org.springframework.test.util.ReflectionTestUtils.setField(ctx.getBean(DraftServices.class),"writable",false);
    assertThrows(ApiException.class,()->drafts.save(new Save(id,2L,updated.body())));
    assertThrows(ApiException.class,()->drafts.discard(id,2L));
    assertEquals(updated,drafts.get(id));
    assertFalse(drafts.options(id,2L).writable());
  }

  @Test
  void submitRetryRollbackHistoryAndAccess() throws Exception {
    var db = ctx.getBean(JdbcTemplate.class);
    var orders = ctx.getBean(com.ondemandmonitoring.order.service.IOrderService.class);
    var auth = ctx.getBean(com.ondemandmonitoring.order.service.IOrderAuthorizationService.class);
    var controller = ctx.getBean(ScopeController.class);
    var writer = ctx.getBean(ScopeSubmitController.class);
    var history = ctx.getBean(OrderScopeService.class);
    var tx = ctx.getBean(org.springframework.transaction.support.TransactionTemplate.class);
    var drafts = ctx.getBean(OrderDraftService.class);
    var d = drafts.save(save(whole));
    var payload =
        com.ondemandmonitoring.order.dto.request.OrderCreateRequest.builder()
            .address("Test")
            .serviceId("s")
            .preferredDateFrom(java.time.LocalDate.now())
            .coverageArea(square(106.003))
            .build();
    var response =
        com.ondemandmonitoring.order.dto.response.OrderCreateResponse.builder().id("new").build();
    var key = UUID.randomUUID();
    when(orders.createOrder(any()))
        .thenAnswer(
            inv -> {
              db.update("insert into orders values('new')");
              return response;
            });
    when(orders.getOrderById("new")).thenReturn(response);
    assertThrows(AccessDeniedException.class, () -> writer.submit(d.id(), 1, key, payload));
    role("CUSTOMER");
    assertThrows(ApiException.class, () -> writer.submit(d.id(), 2, key, payload));
    tx.executeWithoutResult(
        status -> {
          writer.submit(d.id(), 1, key, payload);
          status.setRollbackOnly();
        });
    assertEquals(0, db.queryForObject("select count(*) from orders", Integer.class));
    assertEquals(1, drafts.get(d.id()).version());
    assertEquals("new", writer.submit(d.id(), 1, key, payload).getData().getId());
    assertEquals("new", writer.submit(d.id(), 1, key, payload).getData().getId());
    verify(orders, times(2)).createOrder(any());
    payload.setServiceId("other");
    assertThrows(ApiException.class, () -> writer.submit(d.id(), 1, key, payload));
    assertThrows(ApiException.class, () -> writer.submit(d.id(), 1, UUID.randomUUID(), payload));
    assertThrows(ApiException.class, () -> drafts.get(d.id()));
    var v1 = history.current("new");
    assertThrows(AccessDeniedException.class, () -> controller.history("new"));
    when(auth.canViewOrder("new")).thenReturn(true);
    assertEquals("All", controller.detail("new", v1).getData().body().objects().getFirst().name());
    tx.executeWithoutResult(status -> history.updated("new", null, true, false, null));
    assertEquals(v1, history.current("new"));
    var patch =
        ScopeRepository.JSON.readValue(
            ScopeRepository.json(
                Map.of(
                    "baseScopeRevisionId", v1, "address", "New", "coverageArea", square(106.002))),
            com.ondemandmonitoring.order.dto.request.OrderCustomerUpdateRequest.class);
    tx.executeWithoutResult(status -> history.updated("new", patch, true, true, "UNVERIFIED"));
    assertThrows(
        ApiException.class,
        () ->
            tx.executeWithoutResult(
                status -> history.updated("new", patch, true, true, "UNVERIFIED")));
    assertEquals(
        3, db.queryForObject("select count(*) from order_scope_submissions", Integer.class));
    role("MANAGER");
    var v2 = history.current("new");
    // Restart with submission disabled against the same migrated schema.
    try (var readOnly = new AnnotationConfigApplicationContext()) {
      TestPropertySourceUtils.addInlinedPropertiesToEnvironment(
          readOnly, "odms.objects.wizard-enabled=false", "odms.objects.scope-read-enabled=true");
      readOnly.registerBean(ScopeRepository.class, () -> ctx.getBean(ScopeRepository.class));
      readOnly.registerBean(ScopePhotoStore.class, () -> ctx.getBean(ScopePhotoStore.class));
      readOnly.register(
          ScopeController.class,
          ScopeSubmission.class,
          ScopeSubmitController.class,
          OrderDraftController.class,
          DraftReferenceController.class);
      readOnly.refresh();
      assertTrue(readOnly.getBeansOfType(ScopeSubmitController.class).isEmpty());
      assertTrue(readOnly.getBeansOfType(ScopeSubmission.class).isEmpty());
      assertTrue(readOnly.getBeansOfType(OrderDraftController.class).isEmpty());
      assertTrue(readOnly.getBeansOfType(DraftReferenceController.class).isEmpty());
      assertEquals(2, readOnly.getBean(ScopeController.class).history("new").getData().size());
    }
    assertEquals(
        List.of("UNVERIFIED"), controller.detail("new", v2).getData().assessment().warnings());
    assertEquals(2, controller.history("new").getData().size());
    assertTrue(controller.compare("new", v2, v1).getData().areaChanged());
    assertEquals("Test", controller.detail("new", v1).getData().body().area().address());
    assertEquals("New", controller.detail("new", v2).getData().body().area().address());
    when(auth.canViewOrder("legacy")).thenReturn(true);
    assertTrue(controller.history("legacy").getData().isEmpty());
    assertThrows(ApiException.class, () -> controller.detail("legacy", v1));
    for (String role : List.of("ADMIN", "DRONE_OPERATOR", "INSPECTOR")) {
      role(role);
      assertThrows(AccessDeniedException.class, () -> controller.history("new"));
    }
  }

  @Test
  @Tag("draft-v2")
  void immutableServiceRevisions() throws Exception {
    var db=ctx.getBean(JdbcTemplate.class);
    var scopes=ctx.getBean(ScopeRepository.class);
    var tx=ctx.getBean(org.springframework.transaction.support.TransactionTemplate.class);
    db.update("insert into orders values('fixture'),('other')");
    db.update("update object_service_profiles set active=true where catalog_service_id='legacy'");
    db.update("insert into deliverable_types values(?,true,'Original output','jpg')",output.toString());
    db.update("insert into service_deliverables values('legacy',?)",output.toString());
    var building=plot(0,4,.00008);
    var yard=plot(1,4,.00008);
    var draft=ctx.getBean(OrderDraftService.class).save(save(building,yard));
    var file=UUID.randomUUID();
    db.update("""
        insert into order_draft_references(file_id,draft_id,object_id,request_id,bucket,object_key,size_bytes,width,height,sha256,status)
        values(?,?,?,gen_random_uuid(),'test-bucket','fixture',100,8,6,repeat('a',64),'LINKED')
        """,file,draft.id(),yard.id());
    var serviceId=db.queryForObject("select id from object_service_profiles where catalog_service_id='legacy'",UUID.class);
    var key=DraftReferenceRepository.key("test-only",draft.id(),yard.id(),file);
    byte[] bytes=new byte[100];
    db.update("update order_draft_references set object_key=?,sha256=? where file_id=?",key,
        HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)),file);
    when(ctx.getBean(IMediaObjectStorage.class).open("test-bucket",key))
        .thenAnswer(inv->new IMediaObjectStorage.StoredObjectStream(new java.io.ByteArrayInputStream(bytes),null,"image/jpeg"));
    var request=new CustomRequest(UUID.randomUUID(),"Custom survey","Photograph both sides of the site","","",List.of(file));
    var appId=UUID.randomUUID();
    var point=new FocusPoint(UUID.randomUUID(),106.0008,10.00012,"Gate",0);
    var custom=custom(UUID.randomUUID(),yard.id(),request.requestId(),List.of("d"),List.of(point),List.of(file));
    java.util.function.Function<String,Application> app=note->new Application(appId,building.id(),
        Source.CATALOG,serviceId,null,"","","","",note,List.of(output),true,false,List.of(),List.of());
    java.util.function.Function<List<Application>,Body> scope=apps->new Body(Step.SERVICES_READY,1,area,
        apps.size()==2?List.of(building,yard):List.of(building),Map.of(),2,1L,apps,
        apps.stream().anyMatch(a->request.requestId().equals(a.customRequestId()))?List.of(request):List.of(),List.of());
    var assessment=ctx.getBean(MonitoringAreaService.class).checkRegion(MonitoringAreaService.parse(area.coverageArea()));
    java.util.function.Function<Body,UUID> write=body->tx.execute(status->{
      var base=scopes.head("fixture");
      return scopes.append("fixture","test-admin","fixture",base==null?null:scopes.read("fixture",base),
          body,service.selection(),assessment,DraftGeometry.inspect(body,service.catalog(),Map.of(),null,null,0));
    });
    var v1=write.apply(scope.apply(List.of(app.apply("North gate"),custom)));
    var frozen=scopes.read("fixture",v1);
    var model=com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Model.OBJECT_SERVICES;
    var fixture=new com.ondemandmonitoring.order.domain.Order();
    fixture.setId("fixture");
    fixture.setServiceModel(model);
    var reader=new com.ondemandmonitoring.order.objectservice.OrderServiceReader(db);
    var first=reader.read(List.of(fixture)).get("fixture");
    assertEquals(v1,first.revision());
    assertEquals(2,first.summary().objectCount());
    assertEquals(2,first.summary().serviceApplicationCount());
    assertEquals(1,first.summary().distinctCatalogServiceCount());
    assertEquals(1,first.summary().customRequestCount());
    assertTrue(first.summary().serviceNames().contains("Custom survey"));
    var response=new com.ondemandmonitoring.order.dto.response.OrderCreateResponse();
    response.setId(fixture.getId());
    com.ondemandmonitoring.order.objectservice.OrderServiceReader.apply(response,first);
    assertEquals(model,response.getServiceModel());
    assertNull(response.getServiceId());
    assertFalse(response.isCanEditChecklist());
    assertThrows(ApiException.class,()->com.ondemandmonitoring.order.objectservice.OrderServiceReader.requireSingle(fixture));
    var original=frozen.serviceSnapshot().applications().get(appId);
    var review=ctx.getBean(ManagerScopeReview.class);
    var permissions=ctx.getBean(com.ondemandmonitoring.order.service.IOrderAuthorizationService.class);
    role("MANAGER");
    assertThrows(AccessDeniedException.class,()->review.issues("fixture",v1));
    when(permissions.canViewOrder("fixture")).thenReturn(true);
    var report=review.issues("fixture",v1).getData();
    assertTrue(report.issues().stream().anyMatch(i->i.type().equals("CUSTOM") && i.groupId().equals(request.requestId())));
    assertTrue(report.issues().stream().anyMatch(i->i.type().equals("CHECKLIST_ADVICE")));
    review.summarize(List.of(response));
    assertEquals(report.open(),response.getServiceSummary().managerReviewCount().longValue());
    assertTrue(response.getManagerReview().advice());
    db.update("update order_review_issues set internal_note='private',status='RESOLVED' where revision_id=?",v1);
    db.queryForList("select odms_review_scope(?)",v1);
    assertEquals(0,review.issues("fixture",v1).getData().open());
    assertFalse(ScopeRepository.json(frozen).contains("private"));
    for(var who:List.of("CUSTOMER","ADMIN","INSPECTOR","SYSTEM_OPERATOR","DRONE_OPERATOR")) {
      role(who);
      assertThrows(AccessDeniedException.class,()->review.issues("fixture",v1));
      var clean=new com.ondemandmonitoring.order.dto.response.OrderCreateResponse();
      clean.setId("fixture");
      com.ondemandmonitoring.order.objectservice.OrderServiceReader.apply(clean,first);
      review.summarize(List.of(clean));
      assertNull(clean.getServiceSummary().managerReviewCount());
      assertNull(clean.getManagerReview());
    }
    role("CUSTOMER");
    when(permissions.canViewOrder("fixture")).thenReturn(false);
    assertEquals("Original output",original.outputs().getFirst().name());
    assertEquals(1,db.queryForObject("select count(*) from order_reference_revision_links where revision_id=?",Integer.class,v1));
    db.update("update object_service_profiles set name_vi='Edited' where id=?",serviceId);
    db.update("update deliverable_types set name='Edited' where id=?",output.toString());
    assertEquals(v1,write.apply(scope.apply(List.of(custom,app.apply(" North  gate ")))));
    var v2=write.apply(scope.apply(List.of(app.apply("South gate"),custom)));
    assertEquals(List.of(appId),scopes.read("fixture",v2).entry().changes().applications().modified());
    db.update("update order_review_issues set status='RESOLVED' where revision_id=?",v2);
    var v3=write.apply(scope.apply(List.of(app.apply("South gate"))));
    role("MANAGER");
    when(permissions.canViewOrder("fixture")).thenReturn(true);
    var next=review.issues("fixture",v2).getData();
    // The custom application uses the same renamed output, so its basis also changed.
    assertTrue(next.issues().stream().anyMatch(i->i.type().equals("CUSTOM") && !i.suggestReuse() && v1.equals(i.previousRevision())));
    assertFalse(next.issues().stream().anyMatch(i->i.type().equals("SPECIAL") && i.suggestReuse()));
    assertTrue(review.issues("fixture",v3).getData().issues().stream()
        .anyMatch(i->i.type().equals("SPECIAL") && i.suggestReuse() && v2.equals(i.previousRevision())));
    db.update("update object_service_profiles set active=false where id=?",serviceId);
    assertTrue(review.issues("fixture",v3).getData().issues().stream().anyMatch(i->i.type().equals("UNAVAILABLE")));
    db.update("update object_service_profiles set active=true where id=?",serviceId);
    when(permissions.canViewOrder("fixture")).thenReturn(false);
    role("CUSTOMER");
    var latest=reader.read(List.of(fixture)).get("fixture");
    assertEquals(v3,latest.revision());
    assertEquals(1,latest.summary().serviceApplicationCount());
    assertEquals(List.of("Edited"),latest.summary().serviceNames());
    assertEquals(0,latest.summary().customRequestCount());
    assertEquals(List.of(custom.applicationId()),scopes.read("fixture",v3).entry().changes().applications().removed());
    assertEquals(3,scopes.history("fixture").size());
    assertEquals(frozen,scopes.read("fixture",v1));
    var controller=ctx.getBean(ScopeController.class);
    var auth=ctx.getBean(com.ondemandmonitoring.order.service.IOrderAuthorizationService.class);
    role("CUSTOMER");
    assertThrows(AccessDeniedException.class,()->controller.view("fixture",v1,file));
    when(auth.canViewOrder("fixture")).thenReturn(true);
    assertArrayEquals(bytes,controller.view("fixture",v1,file).getBody());
    assertThrows(ApiException.class,()->controller.view("fixture",UUID.randomUUID(),file));
    assertThrows(AccessDeniedException.class,()->controller.detail("other",v1));
    role("MANAGER");
    assertEquals(List.of(appId),controller.compare("fixture",v3,v1).getData().applications().modified());
    assertThrows(AccessDeniedException.class,()->controller.compare("other",v3,v1));
    for(var role:List.of("ADMIN","INSPECTOR","SYSTEM_OPERATOR","DRONE_OPERATOR")) {
      role(role);
      assertThrows(AccessDeniedException.class,()->controller.view("fixture",v1,file));
    }
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(
        "update order_scope_revisions set body='{}' where id=?",v1));
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(
        "delete from order_object_services where revision_id=?",v2));
    // Fail after inserting the revision. Neither its row nor a new head may survive.
    var missing=new Application(appId,building.id(),Source.CATALOG,serviceId,null,"","","","","invalid",
        List.of(output),true,false,List.of(),List.of(UUID.randomUUID()));
    assertThrows(ApiException.class,()->write.apply(scope.apply(List.of(missing))));
    // Fail on the second row of the point batch, after parents and the first point were written.
    db.execute("alter table order_object_service_focus_points add constraint fail_second_point check(sort_index < 1)");
    var blocked=new Application(appId,building.id(),Source.CATALOG,serviceId,null,"","","","","Batch",
        List.of(output),true,false,List.of(
            new FocusPoint(UUID.randomUUID(),106.00025,10.00012,"Gate 1",0),
            new FocusPoint(UUID.randomUUID(),106.00028,10.00012,"Gate 2",1)),List.of());
    var failure = assertThrows(org.springframework.dao.DataAccessException.class,
        ()->write.apply(scope.apply(List.of(blocked))));
    assertTrue(failure.getMessage().contains("fail_second_point"),failure::getMessage);
    assertEquals(2,db.queryForObject("select count(*) from order_object_service_focus_points",Integer.class));
    db.execute(new org.springframework.core.io.ClassPathResource("seeddata/migrations/add_monitoring_pois.sql")
        .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    assertEquals(2,db.queryForObject("select count(*) from order_service_observation_targets",Integer.class));
    db.update("insert into order_monitoring_pois(poi_id,order_id,object_id) values (?,'fixture',?)",
        point.id(),yard.id());
    db.update("""
        insert into order_monitoring_poi_versions(revision_id,order_id,object_id,poi_id,kind,location)
        select revision_id,'fixture',?,point_id,'POINT',location from order_object_service_focus_points
        where revision_id=? and point_id=?
        """,yard.id(),v1,point.id());
    assertEquals(1,db.update("""
        insert into order_monitoring_poi_services(revision_id,object_id,poi_id,application_id,role,sharing)
        values (?,?,?,?,'PRIORITY','SHARED')
        """,v1,yard.id(),point.id(),custom.applicationId()));
    assertEquals(2,db.queryForObject("select count(*) from order_service_observation_targets",Integer.class));
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(
        "delete from order_monitoring_poi_versions where revision_id=?",v1));
    db.execute(new org.springframework.core.io.ClassPathResource("seeddata/migrations/add_reference_annotations.sql")
        .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    assertEquals(1,db.update("insert into order_poi_reference_links values(?,?,?,?,'BEFORE')",
        v1,yard.id(),point.id(),file));
    assertEquals(1,db.update("insert into order_reference_annotations values(?,?,0,'PIN',0,1,null,null,'edge')",v1,file));
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(
        "insert into order_reference_annotations values(?,?,1,'BOX',0,1,0,0,null)",v1,file));
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(
        "insert into order_reference_annotations values(?,?,1,'PIN',0,0,null,null,null)",v1,UUID.randomUUID()));
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(
        "delete from order_reference_annotations where revision_id=?",v1));
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.update("""
        insert into order_monitoring_poi_versions(revision_id,order_id,object_id,poi_id,kind,location)
        values (?,'fixture',?,?,'POINT',ST_SetSRID(ST_Point(0,0),4326))
        """,v2,yard.id(),point.id()));
    assertEquals(v3,scopes.head("fixture"));
    assertEquals(3,scopes.history("fixture").size());
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(
        "insert into order_service_request_ids values(?,'other')",request.requestId()));
    assertNotEquals(original.service().nameVi(),scopes.read("fixture",v3).serviceSnapshot().applications().get(appId).service().nameVi());
    assertThrows(ApiException.class,()->scopes.read("other",v1));
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(
        "insert into order_custom_service_request_photos values('fixture',?,?,?)",v3,request.requestId(),file));
    assertThrows(org.springframework.dao.DataAccessException.class,()->db.update(
        "insert into order_object_service_focus_points values(?,?,gen_random_uuid(),'outside',0,ST_SetSRID(ST_MakePoint(0,0),4326))",v3,appId));
    db.execute(new org.springframework.core.io.ClassPathResource("seeddata/migrations/verify_scope_services.sql")
        .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    db.execute(new org.springframework.core.io.ClassPathResource("seeddata/migrations/verify_order_review_issues.sql")
        .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
  }

  @Test
  void multiObjectDiffAndFrozenLabels() throws Exception {
    var db = ctx.getBean(JdbcTemplate.class);
    db.update("insert into orders values('multi')");
    var scopes = ctx.getBean(ScopeRepository.class);
    var tx = ctx.getBean(org.springframework.transaction.support.TransactionTemplate.class);
    var assessment =
        ctx.getBean(MonitoringAreaService.class)
            .checkRegion(MonitoringAreaService.parse(area.coverageArea()));
    var catalog = service.selection();
    var a = plot(0, 4, .00008);
    var b = plot(1, 4, .00008);
    var c = plot(2, 4, .00008);
    var d = plot(3, 4, .00008);
    var edited = new Item(a.id(), a.typeCode(), "Edited", "", a.shape(), a.geometry(), a.answers());
    var config = service.catalog();
    java.util.function.Function<Body, UUID> write =
        body ->
            tx.execute(
                status -> {
                  UUID base = scopes.head("multi");
                  return scopes.append(
                      "multi",
                      "test",
                      "test",
                      base == null ? null : scopes.read("multi", base),
                      body,
                      catalog,
                      assessment,
                      DraftGeometry.inspect(body, config, Map.of(), null, null, 0));
                });
    var v1 = write.apply(save(a, b, c).body());
    assertEquals(
        3,
        db.queryForObject(
            "select count(*) from order_monitoring_object_relations where revision_id=? and"
                + " explanation is null and confirmed_by is null",
            Integer.class,
            v1));
    var v2 = write.apply(save(edited, b, c, d).body());
    var v3 = write.apply(save(edited, b, d).body());
    assertEquals(v3, write.apply(save(edited, b, d).body()));
    var verify =
        new org.springframework.core.io.ClassPathResource(
                "seeddata/migrations/verify_order_scopes.sql")
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    db.execute(verify);
    db.update("update order_scope_heads set current_id=? where order_id='multi'", v1);
    assertThrows(org.springframework.dao.DataAccessException.class, () -> db.execute(verify));
    db.update("update order_scope_heads set current_id=? where order_id='multi'", v3);
    assertEquals(List.of(a.id()), scopes.read("multi", v2).entry().changes().modified());
    assertEquals(List.of(d.id()), scopes.read("multi", v2).entry().changes().added());
    assertEquals(List.of(c.id()), scopes.read("multi", v3).entry().changes().removed());
    db.update("delete from osm_geometry_cache");
    assertEquals("Site 0", scopes.read("multi", v1).body().objects().getFirst().name());
    assertEquals(
        catalog.types().getFirst().nameVi(),
        scopes.read("multi", v1).catalog().types().getFirst().nameVi());
    var draft =
        ctx.getBean(OrderDraftService.class)
            .save(new Save(UUID.randomUUID(), 0L, new Body(Step.OBJECTS, 1, area, List.of(a, b))));
    assertThrows(
        ApiException.class,
        () ->
            ctx.getBean(ScopeSubmission.class)
                .submit(
                    draft.id(),
                    1,
                    draft.id(),
                    new com.ondemandmonitoring.order.dto.request.OrderCreateRequest()));
  }

  @Test
  void reservationLimits() throws Exception {
    var db = ctx.getBean(JdbcTemplate.class);
    var drafts = ctx.getBean(OrderDraftService.class);
    var repo = ctx.getBean(DraftReferenceRepository.class);
    var id = UUID.randomUUID();
    var firstObj = plot(0, 4, .00005);
    var secondObj = plot(1, 4, .00005);
    drafts.save(new Save(id, 0L, new Body(Step.OBJECTS, 1, area, List.of(firstObj, secondObj))));
    var photo = new DraftPhoto(new byte[100], 8, 6, "a".repeat(64));
    java.util.concurrent.Callable<Boolean> reserve =
        () -> {
          try {
            repo.reserve(id, firstObj.id(), UUID.randomUUID(), "test-bucket", "test-only", photo);
            return true;
          } catch (ApiException ex) {
            return false;
          }
        };
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
      int accepted = 0;
      for (var result : pool.invokeAll(Collections.nCopies(4, reserve)))
        if (result.get()) accepted++;
      assertEquals(3, accepted);
    }
    db.update("update order_draft_references set status='UPLOADED' where draft_id=?", id);
    assertTrue(reserve.call());
    assertTrue(reserve.call());
    assertFalse(reserve.call(), "A sixth file on one object must be rejected");
    db.update(
        "update order_draft_references set status='UPLOADED',object_id=gen_random_uuid() where"
            + " draft_id=?",
        id);
    db.update(
        """
insert into order_draft_references(file_id,draft_id,object_id,request_id,bucket,object_key,size_bytes,width,height,sha256,status)
select gen_random_uuid(),?,gen_random_uuid(),gen_random_uuid(),'test-bucket','fixture-'||i,100,8,6,repeat('b',64),'UPLOADED' from generate_series(1,4) i
""",
        id);
    // Fill the 2-object order (10-photo / 100 MiB quota) to 90 MiB plus one byte across 9 independent references.
    int remaining = 90 * DraftReferenceRepository.MB;
    db.update(
        "update order_draft_references set size_bytes=? where draft_id=?", remaining / 9, id);
    db.update(
        "update order_draft_references set size_bytes=size_bytes+? where object_key='fixture-1'",
        remaining % 9 + 1);
    var fullSize = new DraftPhoto(new byte[10 * DraftReferenceRepository.MB], 8, 6, "c".repeat(64));
    assertThrows(
        ApiException.class,
        () ->
            repo.reserve(id, firstObj.id(), UUID.randomUUID(), "test-bucket", "test-only", fullSize));
    db.update(
        "update order_draft_references set size_bytes=size_bytes-1 where object_key='fixture-1'");
    repo.reserve(id, firstObj.id(), UUID.randomUUID(), "test-bucket", "test-only", fullSize);
    assertEquals(
        100L * DraftReferenceRepository.MB,
        db.queryForObject(
            "select sum(size_bytes) from order_draft_references where draft_id=?", Long.class, id));
    db.update("update order_draft_references set size_bytes=100 where draft_id=?", id);
    assertFalse(reserve.call());
    assertEquals(
        10,
        db.queryForObject(
            "select count(*) from order_draft_references where draft_id=?", Integer.class, id));
  }

  @Test
  void referenceLifecycle() throws Exception {
    var db = ctx.getBean(JdbcTemplate.class);
    var bootstrap =
        new org.springframework.core.io.ClassPathResource(
                "seeddata/migrations/bootstrap_after_hibernate.sql")
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    int start = bootstrap.indexOf("CREATE TABLE IF NOT EXISTS public.object_cleanup_outbox");
    db.execute(
        bootstrap.substring(start, bootstrap.indexOf(";", start) + 1).replace("public.", ""));
    var api = ctx.getBean(DraftReferenceController.class);
    var drafts = ctx.getBean(OrderDraftService.class);
    var cleanup = ctx.getBean(DraftReferenceCleanup.class);
    var worker = ctx.getBean(ObjectCleanupWorker.class);
    var s = ctx.getBean(IMediaObjectStorage.class);
    var stored = new HashMap<String, byte[]>();
    when(s.inspect(anyString(), anyString()))
        .thenAnswer(
            inv ->
                new IMediaObjectStorage.StoredObjectInfo(
                    (long) stored.get(inv.getArgument(1)).length, "image/jpeg", Map.of()));
    when(s.open(anyString(), anyString()))
        .thenAnswer(
            inv ->
                new IMediaObjectStorage.StoredObjectStream(
                    new java.io.ByteArrayInputStream(stored.get(inv.getArgument(1))),
                    null,
                    "image/jpeg"));
    doAnswer(inv -> stored.remove(inv.getArgument(1)))
        .when(s)
        .delete(eq("test-bucket"), anyString());
    var id = UUID.randomUUID();
    var body = new Body(Step.OBJECTS, 1, area, List.of(whole));
    drafts.save(new Save(id, 0L, body));
    var bytes = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8, 6, 1), "jpg", bytes);
    var photo = new MockMultipartFile("file", "test.jpg", "image/jpeg", bytes.toByteArray());
    var req = UUID.randomUUID();
    assertThrows(AccessDeniedException.class, () -> api.upload(id, whole.id(), req, photo));
    role("CUSTOMER");
    assertThrows(
        ApiException.class,
        () ->
            api.upload(
                id,
                whole.id(),
                req,
                new MockMultipartFile("file", "fake.jpg", "image/jpeg", new byte[] {1})));
    assertThrows(
        ApiException.class,
        () ->
            api.upload(
                id,
                whole.id(),
                req,
                new MockMultipartFile("file", new byte[10 * 1024 * 1024 + 1])));
    doThrow(new IllegalStateException("storage offline"))
        .doAnswer(
            inv -> {
              stored.put(
                  inv.getArgument(1), inv.<java.io.InputStream>getArgument(4).readAllBytes());
              return null;
            })
        .when(s)
        .put(eq("test-bucket"), anyString(), eq("image/jpeg"), anyLong(), any(), anyString());
    assertThrows(ApiException.class, () -> api.upload(id, whole.id(), req, photo));
    var mvc = MockMvcBuilders.standaloneSetup(api).build();
    mvc.perform(
            multipart("/api/order-drafts/" + id + "/references")
                .file(photo)
                .param("objectId", whole.id().toString())
                .param("requestId", req.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").isString());
    var file = api.upload(id, whole.id(), req, photo).getData();
    assertEquals(file, api.upload(id, whole.id(), req, photo).getData());
    for (int i = 1; i < 5; i++) api.upload(id, whole.id(), UUID.randomUUID(), photo);
    assertEquals(5, stored.size());
    assertTrue(
        stored.keySet().stream()
            .allMatch(
                k ->
                    k.startsWith(
                        "orders/staging/drafts/"
                            + id
                            + "/objects/"
                            + whole.id()
                            + "/references/")));
    assertThrows(ApiException.class, () -> api.upload(id, whole.id(), UUID.randomUUID(), photo));
    assertThrows(ApiException.class, () -> api.view(id, file));
    var linked =
        new Item(
            whole.id(),
            "WHOLE_AREA",
            "All",
            "Khu vực giám sát thử nghiệm",
            Shape.WHOLE_AREA,
            null,
            Map.of("HEIGHT", new Answer(false, 40)),
            null,
            false,
            null,
            List.of(file));
    var linkedBody = new Body(Step.OBJECTS, 1, area, List.of(linked));
    assertThrows(
        ApiException.class, () -> drafts.save(new Save(UUID.randomUUID(), 0L, linkedBody)));
    assertThrows(ApiException.class, () -> drafts.save(new Save(id, 2L, linkedBody)));
    cleanup.sweep();
    assertEquals(0, worker.poll());
    drafts.save(new Save(id, 1L, linkedBody));
    assertTrue(api.view(id, file).getBody().length > 0);
    var actor = ctx.getBean(AuthenticatedUserResolver.class);
    when(actor.getCurrentUserId()).thenReturn("other");
    assertThrows(ApiException.class, () -> api.view(id, file));
    assertThrows(ApiException.class, () -> api.upload(id, whole.id(), req, photo));
    when(actor.getCurrentUserId()).thenReturn("test-admin");
    String age = "update order_draft_references set changed_at=now()-interval '25 hours'";
    db.update(age);
    cleanup.sweep();
    assertEquals(5, worker.poll());
    assertEquals(1, stored.size());
    db.update("insert into order_reference_revision_links values(?,?)", UUID.randomUUID(), file);
    drafts.save(new Save(id, 2L, body));
    assertThrows(ApiException.class, () -> api.view(id, file));
    db.update(age);
    cleanup.sweep();
    assertEquals(0, worker.poll());
    db.update("delete from order_reference_revision_links where file_id=?", file);
    cleanup.sweep();
    cleanup.sweep();
    assertEquals(1, worker.poll());
    assertTrue(stored.isEmpty());

    var next = api.upload(id, whole.id(), UUID.randomUUID(), photo).getData();
    var last =
        new Item(
            whole.id(),
            "WHOLE_AREA",
            "All",
            "Khu vực giám sát thử nghiệm",
            Shape.WHOLE_AREA,
            null,
            Map.of("HEIGHT", new Answer(false, 40)),
            null,
            false,
            null,
            List.of(next));
    drafts.save(new Save(id, 3L, new Body(Step.OBJECTS, 1, area, List.of(last))));
    for (String other : List.of("MANAGER", "ADMIN", "INSPECTOR", "DRONE_OPERATOR")) {
      role(other);
      assertThrows(AccessDeniedException.class, () -> api.view(id, next));
    }
    role("CUSTOMER");
    db.update("update order_drafts set expires_at=now()-interval '1 hour' where id=?", id);
    assertThrows(ApiException.class, () -> api.view(id, next));
    try (var connection = dataSource("?currentSchema=" + schema + ",public").getConnection()) {
      connection.setAutoCommit(false);
      try (var stmt =
          connection.prepareStatement("select id from order_drafts where id=? for update")) {
        stmt.setObject(1, id);
        stmt.execute();
        cleanup.sweep();
        assertEquals(0, worker.poll());
      } finally {
        connection.rollback();
      }
    }
    cleanup.sweep();
    assertEquals(1, worker.poll());
    assertTrue(stored.isEmpty());
    var fresh = drafts.save(new Save(UUID.randomUUID(), 0L, body));
    var image = api.upload(fresh.id(), whole.id(), UUID.randomUUID(), photo).getData();
    var ready =
        new Item(
            whole.id(),
            "WHOLE_AREA",
            "All",
            "Khu vực giám sát thử nghiệm",
            Shape.WHOLE_AREA,
            null,
            Map.of("HEIGHT", new Answer(false, 40)),
            null,
            false,
            null,
            List.of(image));
    drafts.save(new Save(fresh.id(), 1L, save(ready).body()));
    var orders = ctx.getBean(com.ondemandmonitoring.order.service.IOrderService.class);
    db.update("insert into orders values('photos')");
    when(orders.createOrder(any()))
        .thenReturn(
            com.ondemandmonitoring.order.dto.response.OrderCreateResponse.builder()
                .id("photos")
                .build());
    var revision =
        ctx.getBean(ScopeSubmission.class)
            .submit(
                fresh.id(),
                2,
                fresh.id(),
                com.ondemandmonitoring.order.dto.request.OrderCreateRequest.builder()
                    .address("Test")
                    .coverageArea(square(106.003))
                    .serviceId("s")
                    .build())
            .getScopeRevisionId();
    var photos = ctx.getBean(ScopePhotoStore.class);
    doThrow(new IllegalStateException("transient copy failure"))
        .doAnswer(
            inv -> {
              stored.put(inv.getArgument(2), stored.get(inv.getArgument(1)));
              return null;
            })
        .when(s)
        .copy(anyString(), anyString(), anyString());
    photos.promote();
    cleanup.sweep();
    assertEquals(0, worker.poll());
    var original = photos.view("photos", revision, image);
    db.update("update order_scope_files set retry_at=now()");
    photos.promote();
    photos.promote();
    assertEquals(1, worker.poll());
    assertEquals(1, stored.size());
    assertTrue(stored.keySet().iterator().next().startsWith("test-only/orders/photos/"));
    assertArrayEquals(original, photos.view("photos", revision, image));
    assertThrows(ApiException.class, () -> photos.view("other", revision, image));
  }

  @Test
  void accessVersionAndGeometry() throws Exception {
    var controller = ctx.getBean(OrderDraftController.class);
    for (String r : List.of("ADMIN", "MANAGER", "INSPECTOR", "DRONE_OPERATOR")) {
      role(r);
      assertThrows(AccessDeniedException.class, controller::list);
    }
    role("CUSTOMER");
    var mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    var request = save(building(106.001, new Answer(false, 0)));
    var json = new ObjectMapper();
    String path = "/api/order-drafts";
    mvc.perform(
            post(path).contentType("application/json").content(json.writeValueAsString(request)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.version").value(1));
    var url = path + "/" + request.id();
    mvc.perform(get(url))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.body.objects[0].answers.FLOORS.value").value(0));
    var inspect = url + "/objects/validate?version=1";
    mvc.perform(post(inspect))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.zones[0].status").value("INSIDE"))
        .andExpect(jsonPath("$.data.zones[0].origin.typeCode").value("BUILDING"));
    mvc.perform(
            post(
                inspect
                    + "&splitId="
                    + request.body().objects().getFirst().id()
                    + "&axis=Y&percent=30"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.split.length()").value(2));
    var change = new Save(request.id(), 1L, save(whole).body());
    mvc.perform(post(path).contentType("application/json").content(json.writeValueAsString(change)))
        .andExpect(status().isOk());
    mvc.perform(post(path).contentType("application/json").content(json.writeValueAsString(change)))
        .andExpect(status().isConflict());
    mvc.perform(post(inspect)).andExpect(status().isConflict());
    for (var bad :
        List.of(
            save(),
            save(whole, whole),
            save(building(106.004, new Answer(true, null))),
            save(building(106.001, new Answer(false, -1))),
            save(building(106.001, new Answer(true, 5))))) {
      mvc.perform(post(path).contentType("application/json").content(json.writeValueAsString(bad)))
          .andExpect(status().isBadRequest());
    }
    when(ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId()).thenReturn("another");
    mvc.perform(post(inspect)).andExpect(status().isNotFound());
    mvc.perform(get(url)).andExpect(status().isNotFound());
    mvc.perform(delete(url + "?version=2")).andExpect(status().isNotFound());
    mvc.perform(get(path)).andExpect(jsonPath("$.data.length()").value(0));
  }

  @Test
  void concurrentLastSlot() throws Exception {
    var drafts = ctx.getBean(OrderDraftService.class);
    for (int i = 0; i < 4; i++) drafts.save(save(whole));
    var gate = new java.util.concurrent.CyclicBarrier(2);
    java.util.concurrent.Callable<Boolean> create =
        () -> {
          gate.await(10, java.util.concurrent.TimeUnit.SECONDS);
          try {
            drafts.save(save(whole));
            return true;
          } catch (ApiException e) {
            return false;
          }
        };
    try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      var a = pool.submit(create);
      var b = pool.submit(create);
      assertNotEquals(a.get(), b.get());
      assertEquals(5, drafts.list().size());
    }
  }

  @Test
  void reducedLimitAndRequiredAnswers() {
    var drafts = ctx.getBean(OrderDraftService.class);
    var db = ctx.getBean(JdbcTemplate.class);
    var item = building(106.001, new Answer(true, null));
    db.update(
        "update monitoring_object_type_fields set required=true where type_code='BUILDING' and"
            + " field_code='FLOORS'");
    var incomplete =
        new Item(
            item.id(), item.typeCode(), item.name(), "", item.shape(), item.geometry(), Map.of());
    assertThrows(ApiException.class, () -> drafts.save(save(incomplete)));
    var stored = drafts.save(save(item, building(106.0025, new Answer(false, 0))));
    db.update(
        "update monitoring_object_settings set"
            + " version=2,settings=jsonb_set(settings,'{objectLimit}','1')");
    assertThrows(ApiException.class, () -> drafts.save(new Save(stored.id(), 1L, stored.body())));
    assertThrows(
        ApiException.class,
        () ->
            drafts.save(
                new Save(stored.id(), 1L, new Body(Step.READY, 2, area, stored.body().objects()))));
    assertEquals(2, drafts.get(stored.id()).body().objects().size());
  }

  @Test
  void validatesOverlapAndRechecksSignatures() {
    var drafts = ctx.getBean(OrderDraftService.class);
    var a = building(106.0015, new Answer(false, 0));
    var b = building(106.002, new Answer(false, 0));
    var request = save(a, b);
    assertThrows(ApiException.class, () -> drafts.save(request));
    var stored =
        drafts.save(new Save(request.id(), 0L, new Body(Step.OBJECTS, 1, area, List.of(a, b))));
    var report = drafts.inspect(stored.id(), 1, null, null, 50);
    var pair = report.pairs().getFirst();
    assertEquals("CONFIRM", pair.decision());
    assertEquals(.75, pair.iou(), 1e-7);
    var reasons = Map.of(pair.signature(), "Independent structures");
    var next =
        drafts.save(
            new Save(stored.id(), 1L, new Body(Step.READY, 1, area, List.of(a, b), reasons)));
    assertEquals(reasons, next.body().reasons());
    var moved =
        new Item(
            a.id(),
            "BUILDING",
            "A",
            "Moved building",
            Shape.RECTANGLE,
            square(106.0016),
            Map.of("HEIGHT", new Answer(false, 40)));
    assertThrows(
        ApiException.class,
        () ->
            drafts.save(
                new Save(
                    stored.id(), 2L, new Body(Step.READY, 1, area, List.of(moved, b), reasons))));
    assertTrue(
        drafts
            .save(
                new Save(
                    stored.id(), 2L, new Body(Step.OBJECTS, 1, area, List.of(moved, b), reasons)))
            .body()
            .reasons()
            .isEmpty());
    assertThrows(
        ApiException.class, () -> drafts.save(save(a, building(106.0015, new Answer(false, 1)))));
  }

  @Test
  void splitAndRecheckArea() {
    var drafts = ctx.getBean(OrderDraftService.class);
    var a = building(106.002, new Answer(false, 0));
    var d = drafts.save(save(a));
    var result = drafts.inspect(d.id(), 1, a.id(), "X", 50);
    assertEquals(2, result.split().size());
    var children =
        result.split().stream()
            .map(
                g ->
                    new Item(
                        UUID.randomUUID(),
                        "BUILDING",
                        "child",
                        "Split child part",
                        Shape.POLYGON,
                        g,
                        Map.of("HEIGHT", new Answer(false, 40)),
                        null,
                        false,
                        a.id()))
            .toList();
    assertThrows(
        ApiException.class,
        () ->
            drafts.save(
                new Save(d.id(), 1L, new Body(Step.READY, 1, area, children.subList(0, 1)))));
    drafts.save(new Save(d.id(), 1L, new Body(Step.READY, 1, area, children)));
    var parts = drafts.inspect(d.id(), 2, null, null, 50);
    assertEquals("TOUCHES", parts.pairs().getFirst().relation());
    assertEquals(a.id(), parts.zones().getFirst().origin().splitFrom());
    var smaller = new Area(square(106.0015), Shape.RECTANGLE, null, 0, "New");
    drafts.save(new Save(d.id(), 2L, new Body(Step.OBJECTS, 1, smaller, children)));
    assertTrue(
        drafts.inspect(d.id(), 3, null, null, 50).zones().stream()
            .anyMatch(z -> z.status().equals("PARTIAL") && z.pieces().size() == 1));
    assertThrows(
        ApiException.class,
        () -> drafts.save(new Save(d.id(), 3L, new Body(Step.READY, 1, smaller, children))));
  }

  @Test
  void thresholdsAndHoles() {
    var config = service.catalog();
    var outer = building(106.01, new Answer(true, null));
    var geom = DraftGeometry.parse(outer.geometry());
    for (var pct : List.of(9.99, 10., 19.99, 20., 49.99, 50., 89.99, 90., 99., 100.)) {
      var inner = building(106 + pct * .0001, new Answer(true, null));
      var pair =
          DraftGeometry.relate(outer, inner, geom, DraftGeometry.parse(inner.geometry()), config);
      assertEquals(
          pct == 100 ? "DENY" : pct >= 50 ? "CONFIRM" : pct >= 10 ? "NOTICE" : "ALLOW",
          pair.decision(),
          "IoU " + pct);
      if (pct >= 90) assertEquals(pct == 100 ? "EQUALS" : "NEAR_DUPLICATE", pair.relation());
      var small = new Area(inner.geometry(), Shape.RECTANGLE, null, 0, "Test");
      var zone =
          DraftGeometry.inspect(
                  new Body(Step.OBJECTS, 1, small, List.of(outer)), config, Map.of(), null, null, 0)
              .zones()
              .getFirst();
      assertEquals(
          pct == 100 ? "INSIDE" : pct >= 90 ? "ALMOST" : pct >= 50 ? "PARTIAL" : "MINOR",
          zone.status(),
          "Coverage " + pct);
      assertTrue(zone.suggested());
    }
    var hole =
        List.of(
            List.of(106.001, 10.0002),
            List.of(106.002, 10.0002),
            List.of(106.002, 10.0008),
            List.of(106.001, 10.0008),
            List.of(106.001, 10.0002));
    var courtyard =
        DraftGeometry.parse(
            Map.of(
                "type",
                "Polygon",
                "coordinates",
                List.of(((List<?>) square(106.003).get("coordinates")).getFirst(), hole)));
    var insideHole = DraftGeometry.parse(Map.of("type", "Polygon", "coordinates", List.of(hole)));
    assertEquals(0, DraftGeometry.size(DraftGeometry.intersection(courtyard, insideHole)));
    assertEquals(8, DraftGeometry.vertices(courtyard));
    assertTrue(DraftGeometry.parse(DraftGeometry.json(courtyard)).equalsTopo(courtyard));
  }

  @Test
  void disconnectedPiecesAndHierarchy() {
    var config = service.catalog();
    var first = building(106.001, new Answer(true, null));
    var right =
        List.of(
            List.of(106.002, 10.),
            List.of(106.003, 10.),
            List.of(106.003, 10.001),
            List.of(106.002, 10.001),
            List.of(106.002, 10.));
    var multi =
        DraftGeometry.parse(
            Map.of(
                "type",
                "MultiPolygon",
                "coordinates",
                List.of(first.geometry().get("coordinates"), List.of(right))));
    assertEquals(2, DraftGeometry.pieces(multi).size());
    assertEquals(2, DraftGeometry.split(multi, "PARTS", 50).size());
    assertTrue(DraftGeometry.parse(DraftGeometry.json(multi)).equalsTopo(multi));
    var parentId = UUID.randomUUID();
    var child =
        new Item(
            first.id(),
            "BUILDING",
            "A",
            "",
            Shape.RECTANGLE,
            first.geometry(),
            Map.of(),
            parentId,
            false,
            null);
    var parent =
        new Item(
            parentId,
            "GREEN_SPACE",
            "B",
            "",
            Shape.RECTANGLE,
            square(106.003),
            Map.of(),
            null,
            true,
            null);
    var report =
        DraftGeometry.inspect(
            new Body(Step.OBJECTS, 1, area, List.of(parent, child)),
            config,
            Map.of(),
            null,
            null,
            0);
    assertEquals("DENY", report.pairs().getFirst().decision());
    var cycle =
        new Item(
            parentId,
            "GREEN_SPACE",
            "B",
            "",
            Shape.RECTANGLE,
            first.geometry(),
            Map.of(),
            child.id(),
            false,
            null);
    assertThrows(
        ApiException.class,
        () ->
            DraftGeometry.inspect(
                new Body(Step.OBJECTS, 1, area, List.of(child, cycle)),
                config,
                Map.of(),
                null,
                null,
                0));
    assertEquals(
        "CONFIRM",
        DraftGeometry.relate(
                child,
                cycle,
                DraftGeometry.parse(child.geometry()),
                DraftGeometry.parse(cycle.geometry()),
                config)
            .decision());
  }

  private OsmFeatures.Data fixture() throws Exception {
    return OsmFeatures.parse(
        new org.springframework.core.io.ClassPathResource("osm/fpt-synthetic.json")
            .getContentAsByteArray());
  }

  private OsmSearch.Page finish(OsmSearch search, UUID id, OsmSearch.Page start) throws Exception {
    var page = start;
    for (int i = 0; i < 100 && page.state().equals("SEARCHING"); i++) {
      Thread.sleep(25);
      page = search.poll(id, start.jobId(), 0, "", "", false);
    }
    return page;
  }

  @Test
  void customerCannotRequestOrSelectMinorOverlap() throws Exception {
    var drafts = ctx.getBean(OrderDraftService.class);
    var search = ctx.getBean(OsmSearch.class);
    when(ctx.getBean(OverpassClient.class).fetch(any(), anyLong())).thenReturn(fixture());
    // Only 25% of parking way/3 is inside the rectangle.
    var box = new Area(square(106.0026), Shape.RECTANGLE, null, 0, "Test");
    var id = drafts.save(new Save(UUID.randomUUID(), 0L,
        new Body(Step.OBJECTS, 1, box, List.of()))).id();
    var page = finish(search, id, search.start(id, false));
    assertEquals("READY", page.state());
    assertEquals(2, page.total());
    assertEquals(0, search.poll(id, page.jobId(), 0, "PARKING", "", true).total());
    assertThrows(ApiException.class, () -> search.select(id, page.jobId(), "way/3", 1, false, true));
    assertEquals(1, drafts.get(id).version());
  }

  @Test
  void offlineOsmLifecycle() throws Exception {
    var drafts = ctx.getBean(OrderDraftService.class);
    var search = ctx.getBean(OsmSearch.class);
    var client = ctx.getBean(OverpassClient.class);
    var controller = ctx.getBean(OsmSearchController.class);
    var draft =
        drafts.save(new Save(UUID.randomUUID(), 0L, new Body(Step.OBJECTS, 1, area, List.of())));
    var id = draft.id();
    assertThrows(AccessDeniedException.class, () -> controller.start(id, false));
    role("CUSTOMER");
    assertThrows(AccessDeniedException.class, () -> ctx.getBean(OsmAdminController.class).health());
    when(client.fetch(any(), anyLong())).thenReturn(fixture());
    var start = search.start(id, false);
    var page = finish(search, id, start);
    assertEquals("READY", page.state());
    assertEquals(3, page.total());
    var f =
        page.items().stream()
            .filter(o -> "BUILDING".equals(o.typeCode()))
            .findFirst()
            .orElseThrow();
    assertEquals("relation/11", f.key());
    assertEquals("Tòa nhà FPT", f.name());
    assertEquals(2, ((List<?>) f.geometry().get("coordinates")).size());
    assertEquals(6, f.answers().get("FLOORS").value());
    assertEquals(25d, f.answers().get("HEIGHT").value());
    assertEquals(
        "PARTIAL",
        page.items().stream()
            .filter(o -> "PARKING".equals(o.typeCode()))
            .findFirst()
            .orElseThrow()
            .status());
    assertEquals(1, search.poll(id, page.jobId(), 0, "BUILDING", "FPT", true).total());
    assertEquals(0, search.poll(id, page.jobId(), 1, "", "", true).items().size());
    var selected = search.select(id, page.jobId(), f.key(), 1, false, false);
    assertEquals(2, selected.version());
    assertEquals(2, search.select(id, page.jobId(), f.key(), 2, false, false).version());
    var osm = selected.body().objects().getFirst();
    var db = ctx.getBean(JdbcTemplate.class);
    assertEquals(1, db.queryForObject("select count(*) from osm_geometry_cache", Integer.class));
    db.update("delete from osm_geometry_cache");
    var z = drafts.inspect(id, 2, null, null, 50).zones().getFirst();
    assertEquals("OSM", z.source());
    assertEquals(f.key(), z.origin().osmKey());

    var translated =
        org.locationtech.jts.geom.util.AffineTransformation.translationInstance(.00001, 0)
            .transform(DraftGeometry.parse(osm.geometry()));
    var shifted =
        new Item(
            osm.id(),
            osm.typeCode(),
            "Moved",
            "",
            Shape.POLYGON,
            DraftGeometry.json(translated),
            Map.of());
    assertThrows(
        ApiException.class,
        () -> drafts.save(new Save(id, 2L, new Body(Step.OBJECTS, 1, area, List.of(shifted)))));
    var far =
        Map.<String, Object>of(
            "type",
            "Polygon",
            "coordinates",
            List.of(
                List.of(
                    List.of(106.001, 10d),
                    List.of(106.002, 10d),
                    List.of(106.002, 10.001),
                    List.of(106.001, 10d))));
    var redraw = new Item(osm.id(), "BUILDING", "Edited", "", Shape.POLYGON, far, Map.of());
    var changed = new Body(Step.OBJECTS, 1, area, List.of(redraw));
    assertThrows(ApiException.class, () -> drafts.save(new Save(id, 2L, changed)));
    drafts.save(new Save(id, 2L, changed, osm.id()));
    assertEquals("MANUAL", drafts.inspect(id, 3, null, null, 50).zones().getFirst().source());
    verify(client, times(1)).fetch(any(), anyLong());
    when(ctx.getBean(AuthenticatedUserResolver.class).getCurrentUserId()).thenReturn("not-owner");
    assertThrows(ApiException.class, () -> search.poll(id, start.jobId(), 0, "", "", true));
    assertThrows(ApiException.class, () -> search.select(id, start.jobId(), f.key(), 3, false, false));
  }

  @Test
  void staleCacheSurvivesProviderFailure() throws Exception {
    var cache = ctx.getBean(OsmCache.class);
    var now = java.time.Instant.now();
    var client = ctx.getBean(OverpassClient.class);
    when(client.fetch(any(), anyLong())).thenThrow(new OverpassClient.Failure(429, 60, false));
    var cell = new OverpassClient.Cell(10600, 1000);
    cache.save(cell.key(), fixture(), now.minusSeconds(90000));
    var drafts = ctx.getBean(OrderDraftService.class);
    var search = ctx.getBean(OsmSearch.class);
    var d =
        drafts.save(new Save(UUID.randomUUID(), 0L, new Body(Step.OBJECTS, 1, area, List.of())));
    var page = finish(search, d.id(), search.start(d.id(), false));
    assertEquals("STALE", page.state());
    assertEquals(3, page.total());
    verify(client, timeout(2000).times(1)).fetch(any(), anyLong());
    assertEquals(page.jobId(), search.start(d.id(), true).jobId());
    var empty = new OsmFeatures.Data(List.of(), true);
    cache.save("empty", empty, now);
    assertNull(cache.load("empty", now.plusSeconds(901)));
    assertNotNull(cache.load(cell.key(), now));
    assertNull(cache.load(cell.key(), now.plusSeconds(604800)));
    assertThrows(
        java.io.IOException.class,
        () -> OsmFeatures.parse("{\"remark\":\"timeout\",\"elements\":[]}".getBytes()));
    search.cancel(d.id(), page.jobId());
    assertThrows(ApiException.class, () -> search.poll(d.id(), page.jobId(), 0, "", "", true));
  }

  @Test
  void coalescesAndRejectsChangedAreas() throws Exception {
    var drafts = ctx.getBean(OrderDraftService.class);
    var search = ctx.getBean(OsmSearch.class);
    var client = ctx.getBean(OverpassClient.class);
    var release = new java.util.concurrent.CountDownLatch(1);
    var data = fixture();
    when(client.fetch(any(), anyLong()))
        .thenAnswer(
            call -> {
              release.await(5, java.util.concurrent.TimeUnit.SECONDS);
              return data;
            });
    var body = new Body(Step.OBJECTS, 1, area, List.of());
    var a = drafts.save(new Save(UUID.randomUUID(), 0L, body));
    var b = drafts.save(new Save(UUID.randomUUID(), 0L, body));
    var one = search.start(a.id(), false);
    var two = search.start(b.id(), false);
    release.countDown();
    assertEquals("READY", finish(search, a.id(), one).state());
    assertEquals("READY", finish(search, b.id(), two).state());
    verify(client, times(1)).fetch(any(), anyLong());
    var smaller = new Area(square(106.001), Shape.RECTANGLE, null, 0, "Smaller");
    drafts.save(new Save(a.id(), 1L, new Body(Step.OBJECTS, 1, smaller, List.of())));
    assertThrows(ApiException.class, () -> search.poll(a.id(), one.jobId(), 0, "", "", false));
    var latest = finish(search, a.id(), search.start(a.id(), false));
    assertEquals(1, latest.total());
    verify(client, times(1)).fetch(any(), anyLong());
  }

  @Test
  void adminPreparesOnlyAnActiveRegion() throws Exception {
    var regions =
        ctx.getBean(com.ondemandmonitoring.review.repository.ReviewRegionPolicyRepository.class);
    var policy = new com.ondemandmonitoring.review.domain.ReviewRegionPolicy();
    policy.setActive(true);
    policy.setCode("FPT");
    policy.setName("FPT");
    policy.setServiceArea(MonitoringAreaService.parse(square(106.1)));
    when(regions.findByCode("FPT")).thenReturn(Optional.of(policy));
    when(regions.findAllByActiveTrueOrderByPriorityDescCodeAsc()).thenReturn(List.of(policy));
    var controller = ctx.getBean(OsmAdminController.class);
    var client = ctx.getBean(OverpassClient.class);
    when(client.fetch(any(), anyLong())).thenReturn(fixture());
    var mvc =
        MockMvcBuilders.standaloneSetup(controller)
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    String path = "/api/admin/monitoring-objects/map";
    mvc.perform(get(path))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.regions[0].code").value("FPT"));
    mvc.perform(post(path + "?code=FPT")).andExpect(jsonPath("$.data.state").value("LIMIT"));
    mvc.perform(post(path + "?code=FPT&lat=11&lon=106.001")).andExpect(status().isBadRequest());
    var search = ctx.getBean(OsmSearch.class);
    var page = search.prepare("FPT", false, 10.0005, 106.001);
    assertEquals("READY", finish(search, null, page).state());
    verify(client, times(1)).fetch(any(), anyLong());
  }

  @Test
  void encodedDraftLimitCountsUtf8BytesBeforeDiscardingUnusedReasons() {
    var drafts = ctx.getBean(OrderDraftService.class);
    var repo = ctx.getBean(OrderDraftRepository.class);
    var id = UUID.randomUUID();
    // Isolate the service byte guard from MVC's smaller per-field constraint.
    var reasons = new HashMap<String,String>();
    var key = "a".repeat(64);
    reasons.put(key, "ế");
    var body = new Body(Step.OBJECTS, 1, area, List.of(whole), reasons);
    int available = 2 * 1024 * 1024 - repo.encode(body).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    reasons.put(key, "ế" + "a".repeat(available));
    var accepted = drafts.save(new Save(id,0L,body));
    reasons.put(key, reasons.get(key)+"b");
    var error = assertThrows(ApiException.class, () -> drafts.save(new Save(id,1L,body)));
    assertTrue(error.getMessage().contains("2 MB"));
    assertEquals(accepted.version(), drafts.get(id).version());
  }

  @Test
  void jpegAtExactlyTenMiBAndOneByteOver() throws Exception {
    var bytes = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8,6,1),"jpg",bytes);
    int limit = 10 * DraftReferenceRepository.MB;
    var image = Arrays.copyOf(bytes.toByteArray(),limit);
    assertEquals(8,DraftPhoto.read(new MockMultipartFile("file",image),10).width());
    var larger = new MockMultipartFile("file",Arrays.copyOf(image,limit+1));
    assertThrows(ApiException.class,()->DraftPhoto.read(larger,10));
  }

  private void activateSiteServices(JdbcTemplate db) {
    db.execute("""
        INSERT INTO services VALUES ('exterior','EXTERIOR_INSPECTION',true), ('construction','CONSTRUCTION_PROGRESS',true);
        INSERT INTO service_checklists VALUES ('exterior','c',1,true), ('construction','c',1,true);
        INSERT INTO service_deliverables VALUES ('exterior','d'), ('construction','d');
        UPDATE object_service_profiles p SET catalog_service_id=s.id,active=true FROM services s
          WHERE p.code=s.code;
        """);
  }

  @Test
  @Tag("draft-v2")
  void factoryOffersThreeSourcesButFreezesOnlyTheChosenService() {
    var drafts = ctx.getBean(OrderDraftService.class);
    var db = ctx.getBean(JdbcTemplate.class);
    activateSiteServices(db);
    var factory = site(0,"INDUSTRIAL");
    var id = drafts.save(save(factory)).id();
    var options = drafts.options(id,1L).services();
    assertEquals(3,options.size());
    for (var option : options)
      assertEquals(List.of(new DraftServices.Checklist("survey",true)),option.checklists());
    var selections = options.stream().map(s -> new Application(UUID.randomUUID(),factory.id(),
        Source.CATALOG,s.id(),null,"","","","","",List.of(),true,true,List.of(),List.of())).toList();
    var body = new Body(Step.SERVICES_READY,1,area,List.of(factory),Map.of(),2,1L,selections,List.of(),List.of());
    assertThrows(ApiException.class,()->drafts.save(new Save(id,1L,body)));
    assertEquals(1,drafts.get(id).version());
    var chosen=selections.getFirst();
    var single=new Body(Step.SERVICES_READY,1,area,List.of(factory),Map.of(),2,1L,List.of(chosen),List.of(),List.of());
    drafts.save(new Save(id,1L,single));
    var frozen=ScopeServices.freeze(db,ctx.getBean(DraftServices.class),drafts.get(id).body(),"fixture","customer");
    assertEquals(1,frozen.applications().size());
    assertEquals(chosen.serviceId(),frozen.applications().get(chosen.applicationId()).service().id());
  }

  @Test
  @Tag("draft-v2")
  void threeBuildingsKeepIndependentSelectionsAcrossBulkEdits() {
    var drafts = ctx.getBean(OrderDraftService.class);
    activateSiteServices(ctx.getBean(JdbcTemplate.class));
    var items = List.of(plot(0,4,.00008),plot(1,4,.00008),plot(2,4,.00008));
    var targets = items.stream().map(Item::id).toList();
    var id = drafts.save(save(items.toArray(Item[]::new))).id();
    var keys = drafts.options(id,1L).services().stream()
        .map(s -> new BulkSelection.Key(Source.CATALOG,s.id())).toList();
    drafts.save(new Save(id,1L,new Body(Step.SERVICES,1,area,items,Map.of(),2,1L,List.of(),List.of(),List.of())));
    var service = List.of(keys.getFirst());
    var add = new BulkSelection(BulkSelection.Mode.ADD,targets,service,null,false,List.of());
    var all = applyBulk(drafts,id,2,add).body().serviceApplications();
    assertEquals(3,all.stream().map(Application::applicationId).distinct().count());
    var first = all.stream().filter(a->a.objectId().equals(targets.getFirst())).findFirst().orElseThrow();
    var remove = new BulkSelection(BulkSelection.Mode.REMOVE,List.of(targets.getLast()),service,null,false,List.of());
    assertEquals(2,applyBulk(drafts,id,3,remove).body().serviceApplications().size());
    var replace = new BulkSelection(BulkSelection.Mode.REPLACE,List.of(targets.get(1)),
        List.of(keys.get(1)),null,false,List.of());
    assertTrue(applyBulk(drafts,id,4,replace).body().serviceApplications().contains(first));
    var copy = new BulkSelection(BulkSelection.Mode.COPY,List.of(targets.getLast()),service,targets.getFirst(),false,List.of());
    var after = applyBulk(drafts,id,5,copy).body().serviceApplications();
    assertTrue(after.contains(first));
    assertEquals(3,after.size());
    assertEquals(3,after.stream().map(Application::applicationId).distinct().count());
    assertTrue(after.stream().anyMatch(a->a.objectId().equals(targets.get(1)) && keys.get(1).id().equals(a.serviceId())));
    assertTrue(after.stream().anyMatch(a->a.objectId().equals(targets.getLast()) && first.serviceId().equals(a.serviceId())));
  }

  private Item site(int index, String type) {
    var shape = plot(index,4,.00008);
    return new Item(shape.id(),type,shape.name(),"Site description "+index,shape.shape(),shape.geometry(),Map.of("HEIGHT", new Answer(false, 40)));
  }

  @Test
  @Tag("draft-v2")
  void threeFactoriesRetainSharedPanelPhotoAfterOneSeparates() {
    var drafts = ctx.getBean(OrderDraftService.class);
    var files = ctx.getBean(DraftReferenceRepository.class);
    var db = ctx.getBean(JdbcTemplate.class);
    var items = List.of(site(0,"INDUSTRIAL"),site(1,"INDUSTRIAL"),site(2,"INDUSTRIAL"));
    var id = drafts.save(new Save(UUID.randomUUID(),0L,new Body(Step.OBJECTS,1,area,items))).id();
    var file = files.reserve(id,items.getFirst().id(),UUID.randomUUID(),"test","panel",
        new DraftPhoto(new byte[100],8,6,"c".repeat(64))).id();
    files.finish(file,true);
    var panel = new CustomRequest(UUID.randomUUID(),"Solar panels","Inspect panels on the roof","","",List.of(file));
    var apps = items.stream().map(item -> new Application(UUID.randomUUID(),item.id(),Source.CUSTOM,
        null,panel.requestId(),"","","","","",List.of(),true,true,List.of(),List.of())).toList();
    var shared = new Body(Step.SERVICES_READY,1,area,items,Map.of(),2,1L,apps,List.of(panel),List.of());
    drafts.save(new Save(id,1L,shared));
    var separate = new CustomRequest(UUID.randomUUID(),"Solar panels east","Inspect only the east array",
        "","",List.of(file),panel.requestId());
    var changed = new ArrayList<>(apps);
    changed.set(0,new Application(UUID.randomUUID(),items.getFirst().id(),Source.CUSTOM,null,
        separate.requestId(),"","","","","",List.of(),true,true,List.of(),List.of()));
    var next = new Body(Step.SERVICES_READY,1,area,items,Map.of(),2,1L,changed,List.of(panel,separate),List.of());
    applyPreview(drafts,id,2,next);
    var saved = drafts.get(id).body();
    assertEquals(apps.subList(1,3),saved.serviceApplications().subList(1,3));
    assertEquals(panel,saved.customServiceRequests().getFirst());
    assertEquals(1,files.files(id,"true").size());
    assertEquals(3,db.queryForObject("select count(distinct object_id) from order_draft_service_files",Integer.class));
    assertEquals(shared,restore(drafts,id).body());
  }

  private Item plot(int index, int vertices, double radius) {
    var ring = new ArrayList<List<Double>>();
    double x = 106.00025 + (index % 5) * .00055, y = 10.00012 + (index / 5) * .00024;
    for (int i = 0; i < vertices; i++) {
      double angle = i * 2 * Math.PI / vertices;
      ring.add(List.of(x + Math.cos(angle) * radius, y + Math.sin(angle) * radius));
    }
    ring.add(ring.getFirst());
    return new Item(
        UUID.randomUUID(),
        "BUILDING",
        "Site " + index,
        "Plot description " + index,
        Shape.POLYGON,
        Map.of("type", "Polygon", "coordinates", List.of(ring)),
        Map.of("FLOORS", new Answer(true, null), "HEIGHT", new Answer(false, 40)));
  }

  @Test
  void objectAndGeometryBudgetsPreserveLastGoodVersion() {
    ctx.getBean(JdbcTemplate.class)
        .update("update monitoring_object_settings set settings=jsonb_set(settings,'{objectLimit}','20')");
    var drafts = ctx.getBean(OrderDraftService.class);
    var items = new ArrayList<Item>();
    for (int i = 0; i < 20; i++) items.add(plot(i, 100, .00008));
    assertThrows(ApiException.class, () -> drafts.save(save()));
    var stored = drafts.save(save(items.subList(0, 15).toArray(Item[]::new)));
    var full = drafts.save(new Save(stored.id(), 1L, save(items.toArray(Item[]::new)).body()));
    assertEquals(20, drafts.get(full.id()).body().objects().size());
    assertEquals(190, drafts.inspect(full.id(), 2, null, "X", 50).pairs().size());
    for (var bad : List.of(plot(0, 101, .00008), plot(0, 4, .0000001))) {
      var invalid = new ArrayList<>(items);
      invalid.set(0, bad);
      assertThrows(
          ApiException.class,
          () -> drafts.save(new Save(full.id(), 2L, new Body(Step.READY, 1, area, invalid))));
    }
    items.add(plot(20, 4, .00005));
    assertThrows(
        ApiException.class,
        () -> drafts.save(new Save(full.id(), 2L, new Body(Step.OBJECTS, 1, area, items))));
    var fragments = items.stream().limit(11).map(i -> i.geometry().get("coordinates")).toList();
    assertEquals(
        10,
        DraftGeometry.parse(Map.of("type", "MultiPolygon", "coordinates", fragments.subList(0, 10)))
            .getNumGeometries());
    assertThrows(
        ApiException.class,
        () -> DraftGeometry.parse(Map.of("type", "MultiPolygon", "coordinates", fragments)));
    var oversized =
        new Item(
            UUID.randomUUID(),
            "BUILDING",
            "x",
            "",
            Shape.POLYGON,
            Map.of("padding", "x".repeat(2 * 1024 * 1024)),
            Map.of());
    assertThrows(
        ApiException.class, () -> drafts.save(new Save(full.id(), 2L, save(oversized).body())));
    assertEquals(2, drafts.get(full.id()).version());
  }

  @Test
  void profileDraftAndWarmCache() throws Exception {
    ctx.getBean(JdbcTemplate.class)
        .update("update monitoring_object_settings set settings=jsonb_set(settings,'{objectLimit}','20')");
    var drafts = ctx.getBean(OrderDraftService.class);
    var cache = ctx.getBean(OsmCache.class);
    var data = fixture();
    var now = java.time.Instant.now();
    cache.save("phase2", data, now);
    var id = UUID.randomUUID();
    long version = 0;
    for (int n : List.of(1, 20)) {
      var items = new ArrayList<Item>();
      for (int i = 0; i < n; i++) items.add(plot(i, 4, .00008));
      var body = new Body(Step.READY, 1, area, items);
      var timings = new long[3][20];
      for (int i = -3; i < 20; i++) {
        long start = System.nanoTime();
        version = drafts.save(new Save(id, version, body)).version();
        long saved = System.nanoTime();
        assertEquals(n, drafts.inspect(id, version, null, "X", 50).zones().size());
        long checked = System.nanoTime();
        assertEquals(data.features().size(), cache.load("phase2", now).read().features().size());
        if (i >= 0) {
          timings[0][i] = saved - start;
          timings[1][i] = checked - saved;
          timings[2][i] = System.nanoTime() - checked;
        }
      }
      for (var row : timings) Arrays.sort(row);
      System.out.printf(
          Locale.ROOT,
          "P207 objects=%d samples=20 p95_ms save=%.2f validate=%.2f cache=%.2f payload=%d"
              + " heap_mb=%d%n",
          n,
          timings[0][18] / 1e6,
          timings[1][18] / 1e6,
          timings[2][18] / 1e6,
          ScopeRepository.json(body).length(),
          (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576);
    }
    verifyNoInteractions(ctx.getBean(OverpassClient.class));
  }

  @Test
  void quotaAndExpiry() {
    var drafts = ctx.getBean(OrderDraftService.class);
    var first = drafts.save(save(building(106.001, new Answer(true, null))));
    for (int i = 1; i < 5; i++) drafts.save(save(whole));
    assertThrows(ApiException.class, () -> drafts.save(save(whole)));
    ctx.getBean(JdbcTemplate.class)
        .update("update order_drafts set expires_at=now()-interval '1 day' where id=?", first.id());
    assertThrows(ApiException.class, () -> drafts.get(first.id()));
    var next = drafts.save(save(whole));
    assertEquals(5, drafts.list().size());
    drafts.discard(next.id(), next.version());
    assertEquals(4, drafts.list().size());
    assertThrows(ApiException.class, () -> drafts.get(next.id()));
  }
}
