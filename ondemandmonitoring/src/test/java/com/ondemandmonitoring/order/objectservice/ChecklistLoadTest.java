package com.ondemandmonitoring.order.objectservice;

import static org.junit.jupiter.api.Assertions.*;
import static com.ondemandmonitoring.order.objectservice.ChecklistPreview.*;
import static com.ondemandmonitoring.order.objectservice.ChecklistRuleService.*;
import com.ondemandmonitoring.order.draft.OrderDraft.*;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.Application;
import com.ondemandmonitoring.order.objectservice.ObjectServiceContract.FocusPoint;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Synthetic, no HTTP or database. The integration budget is measured separately. */
class ChecklistLoadTest {
  record Size(int objects,int apps,int tasks,int points,int photos) {}
  record Fixture(Body body,List<Rule> rules) {}

  private Fixture fixture(Size size) {
    var objects=new ArrayList<Item>();
    var apps=new ArrayList<Application>();
    var rules=new ArrayList<Rule>();
    for(int i=0;i<size.objects();i++) objects.add(new Item(UUID.randomUUID(),"BUILDING","Site "+i,"",
        Shape.POLYGON,null,Map.of()));
    var profiles=new HashMap<Integer,UUID>();
    for(int i=0;i<size.apps();i++) {
      int count=size.tasks()/size.apps()+(i<size.tasks()%size.apps()?1:0);
      int index=10*(i/size.objects())+count;
      UUID profile=profiles.computeIfAbsent(index,k->{
        UUID id=UUID.randomUUID();
        for(int n=0;n<count;n++) rules.add(new Rule(rules.size()+1,id,null,"T"+k+"-"+n,1,
            "Toàn cảnh","Overview","IMAGE",new Policy(Mode.REQUIRED,new Range(1,1,3),null,null)));
        return id;
      });
      var points=new ArrayList<FocusPoint>();
      for(int p=i;p<size.points();p+=size.apps()) points.add(new FocusPoint(UUID.randomUUID(),106,10,"",points.size()));
      var photos=new ArrayList<UUID>();
      for(int p=i;p<size.photos();p+=size.apps()) photos.add(UUID.randomUUID());
      apps.add(new Application(UUID.randomUUID(),objects.get(i%size.objects()).id(),ObjectServiceContract.Source.CATALOG,
          profile,null,"","","","","",List.of(),false,false,points,photos));
    }
    return new Fixture(new Body(Step.SERVICES_READY,1,null,objects,Map.of(),2,1L,apps,List.of(),List.of()),rules);
  }

  @Test @EnabledIfEnvironmentVariable(named="ODMS_CHECKLIST_LOAD",matches="isolated")
  void concurrentPreview() throws Exception {
    var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
    for(var size:List.of(new Size(1,1,5,2,1),new Size(5,12,35,15,8),new Size(12,30,90,60,20),
        new Size(20,50,150,100,30),new Size(20,50,150,250,30))) {
      var f=fixture(size);
      long start=System.nanoTime();
      var initial=calculate(f.body(),f.rules(),List.of());
      double first=(System.nanoTime()-start)/1e6;
      assertEquals(size.tasks(),initial.tasks().size());
      assertTrue(initial.blocking().isEmpty(),initial.blocking().toString());
      var expected=mapper.writeValueAsBytes(initial);
      System.out.printf(Locale.ROOT,"P417 matrix=%s first_ms=%.2f bytes=%d%n",size,first,expected.length);
      for(int users:new int[]{1,5,10,20}) {
        var samples=new long[users*20];
        var gate=new CyclicBarrier(users);
        try(var pool=Executors.newFixedThreadPool(users)) {
          var jobs=new ArrayList<Future<?>>();
          for(int u=0;u<users;u++){
            int offset=u*20;
            jobs.add(pool.submit(()->{
              gate.await(30,TimeUnit.SECONDS);
              for(int n=0;n<20;n++){
                long t=System.nanoTime();
                var result=calculate(f.body(),f.rules(),List.of());
                samples[offset+n]=System.nanoTime()-t;
                assertEquals(initial.tasks().size(),result.tasks().size());
                assertEquals(initial.order(),result.order());
              }
              return null;
            }));
          }
          for(var job:jobs) job.get(90,TimeUnit.SECONDS);
        }
        Arrays.sort(samples);
        var runtime=Runtime.getRuntime();
        System.out.printf(Locale.ROOT,"P417 users=%d samples=%d p95_ms=%.2f heap_mib=%d%n",
            users,samples.length,samples[users*19-1]/1e6,(runtime.totalMemory()-runtime.freeMemory())/1048576);
      }
    }
  }
}
