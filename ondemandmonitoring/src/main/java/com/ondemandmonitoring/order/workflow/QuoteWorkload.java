package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.order.draft.ChecklistReadiness.Work;
import java.util.*;

/** EvidencePlan has already consolidated compatible sources within each object. */
record QuoteWorkload(long images,long videos,long seconds,List<Allocation> allocations,Set<String> blocked){
    record Allocation(UUID objectId,String work,String group,int images,int videos,int secondsPerVideo){}
    static QuoteWorkload measure(List<Work> works){
        long images=0,videos=0,seconds=0;
        var blocked=new TreeSet<String>();
        var rows=new ArrayList<Allocation>();
        var seen=new HashSet<List<Object>>();
        for(var w:works){
            if(w.output()!=null||w.inputs().size()!=1||w.objectId()==null){blocked.add("PRICING_INPUT");continue;}
            var groups=w.inputs().getFirst().path("groups");
            if(!groups.isArray()||groups.isEmpty())blocked.add("DELIVERABLE");
            for(var group:groups){
                String key=group.path("key").asText("");
                if(key.isBlank()||!seen.add(List.of(w.objectId(),w.key(),key))){
                    blocked.add("DUPLICATES");
                    continue;
                }
                if(!group.path("issues").isMissingNode()&&!group.path("issues").isEmpty())blocked.add("MEDIA");
                var totals=group.path("totals");
                int count=totals.path("images").asInt(-1),clips=totals.path("videos").asInt(-1);
                int duration=totals.path("seconds").asInt(0);
                if(count<0||clips<0||count==0&&clips==0){blocked.add("MEDIA");continue;}
                if(clips==0?duration!=0:duration<=0||duration%clips!=0){blocked.add("DURATION");continue;}
                int each=clips==0?0:duration/clips;
                if(clips>0&&each<group.path("segmentSeconds").asInt(0))blocked.add("DURATION");
                boolean shared=group.path("sharePoints").asBoolean(false);
                long required=0;
                for(var point:group.path("points")){
                    int n=point.asInt(-1);
                    if(n<0)blocked.add("POI");
                    required=shared?Math.max(required,n):required+n;
                }
                if(count<required)blocked.add("POI");
                if(count>0&&count<group.path("angles").size())blocked.add("MEDIA");
                rows.add(new Allocation(w.objectId(),w.key(),key,count,clips,each));
                images+=count;
                videos+=clips;
                seconds+=duration;
            }
        }
        return new QuoteWorkload(images,videos,seconds,List.copyOf(rows),Set.copyOf(blocked));
    }
}
