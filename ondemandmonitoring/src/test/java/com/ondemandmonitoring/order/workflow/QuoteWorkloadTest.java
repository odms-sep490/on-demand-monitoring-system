package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.order.draft.ChecklistReadiness.Work;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class QuoteWorkloadTest {
    private final JsonMapper json=JsonMapper.builder().build();

    private Work work(UUID object,String key,String group,String... apps){
        var input=json.createObjectNode();
        input.set("groups",json.readTree("["+group+"]"));
        input.set("sources",json.valueToTree(Arrays.stream(apps).map(a->Map.of("applicationId",a)).toList()));
        return new Work(key,object,List.of(key),List.of(input),null,null,0);
    }
    private String photo(int count){
        return """
            {"key":"overview","totals":{"images":%d,"videos":0}}
            """.formatted(count);
    }
    @Test void independentPointsRequireFourImagesAndClipsKeepIndividualDurations(){
        UUID[] objects={UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID()};
        var tasks=new ArrayList<Work>();
        var group="""
            {"key":"details","sharePoints":false,"points":{"a":1,"b":1,"c":1,"d":1},"totals":{"images":%d,"videos":0}}
            """;
        tasks.add(work(objects[0],"detail",group.formatted(3),"app0"));
        for(int i=1;i<=11;i++)
            tasks.add(work(objects[i%4],"item"+i,photo(i<=9?3:4),"app"+(i%4)));
        tasks.add(work(objects[0],"clips","""
            {"key":"entry","totals":{"images":0,"videos":1,"seconds":30}},
            {"key":"perimeter","totals":{"images":0,"videos":1,"seconds":60}}
            ""","app4"));
        assertEquals(13,tasks.size());
        var initial=QuoteWorkload.measure(tasks);
        assertEquals(38,initial.images());
        assertEquals(Set.of("POI"),initial.blocked());
        tasks.set(0,work(objects[0],"detail",group.formatted(4),"app0"));
        var revised=QuoteWorkload.measure(tasks);
        assertTrue(revised.blocked().isEmpty());
        assertEquals(39,revised.images());
        assertEquals(2,revised.videos());
        assertEquals(90,revised.seconds());
        assertEquals(List.of(30,60),revised.allocations().stream().filter(a->a.videos()>0)
            .map(QuoteWorkload.Allocation::secondsPerVideo).toList());
    }
    @Test void sharedSourcesCountOncePerObjectAndSeparateObjectsNeverMerge(){
        var first=work(UUID.randomUUID(),"common",photo(4),"a","b");
        var second=work(UUID.randomUUID(),"common",photo(4),"c");
        assertEquals(4,QuoteWorkload.measure(List.of(first)).images());
        var both=QuoteWorkload.measure(List.of(first,second));
        assertEquals(8,both.images());
        assertTrue(both.blocked().isEmpty());
        assertEquals(Set.of("DUPLICATES"),QuoteWorkload.measure(List.of(first,first)).blocked());
    }
    @Test void sharedPointsUseMaximumAndClipSecondsAreAlreadyAggregated(){
        var result=QuoteWorkload.measure(List.of(work(UUID.randomUUID(),"same","""
            {"key":"x","points":{"a":2,"b":3},"sharePoints":true,"totals":{"images":3,"videos":2,"seconds":60}}
            ""","a")));
        assertTrue(result.blocked().isEmpty());
        assertEquals(30,result.allocations().getFirst().secondsPerVideo());
        assertEquals(60,result.seconds());
    }
}
