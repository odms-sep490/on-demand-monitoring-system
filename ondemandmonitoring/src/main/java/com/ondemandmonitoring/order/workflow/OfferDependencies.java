package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.exception.ApiException;
import com.ondemandmonitoring.common.exception.ErrorCode;
import com.ondemandmonitoring.order.draft.ScopeRepository;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** Graph of public fields in a single immutable scope. Never take edges from the client. */
final class OfferDependencies {
    private final Map<String, Set<String>> graph = new HashMap<>();
    private final Map<String, Set<String>> purposes = new HashMap<>();

    OfferDependencies() {
        graph.put("address", Set.of());
        graph.put("original", Set.of());
    }

    void object(String id, String parent) {
        graph.put("name/"+id, Set.of(parent == null ? "address" : "description/"+parent));
        graph.put("description/"+id, Set.of("name/"+id));
    }

    void service(String id, String application) {
        String key="purpose/"+application;
        graph.put(key, Set.of("description/"+id));
        purposes.computeIfAbsent(id, ignored -> new HashSet<>()).add(key);
    }

    void task(String id, String item, String application) {
        var parents=graph.computeIfAbsent("task/"+id+"/"+item, ignored -> new HashSet<>());
        parents.add("description/"+id);
        if (application == null) parents.addAll(purposes.getOrDefault(id, Set.of()));
        else parents.add("purpose/"+application);
    }

    static Map<String,ScopeOffers.Dependency> snapshot(JdbcTemplate db, UUID scope, List<ScopeOffers.Line> changes) {
        var dependencies=new OfferDependencies();
        db.query("select object_id,parent_id from order_monitoring_object_versions where revision_id=?",
            r->{dependencies.object(r.getString(1),r.getString(2));},scope);
        db.query("select object_id,application_id from order_object_services where revision_id=?",
            r->{dependencies.service(r.getString(1),r.getString(2));},scope);
        db.query("""
            select i.object_id,i.item_key,s.application_id from order_checklist_items i
            left join order_checklist_item_sources s on s.scope_id=i.scope_revision_id
              and s.object_id=i.object_id and s.item_key=i.item_key
            where i.scope_revision_id=? and i.item_key is not null
            """,r->{dependencies.task(r.getString(1),r.getString(2),r.getString(3));},scope);
        return dependencies.snapshot(changes);
    }

    Map<String,ScopeOffers.Dependency> snapshot(List<ScopeOffers.Line> changes) {
        var hashes=new TreeMap<String,String>();
        for (var line:changes) {
            if (hashes.put(line.field(),ScopeRepository.digest(line))!=null) throw invalid();
        }
        var result=new TreeMap<String,ScopeOffers.Dependency>();
        for (var field:hashes.keySet()) {
            var inputs=new TreeMap<String,String>();
            var seen=new HashSet<String>();
            var queue=new ArrayDeque<String>();
            queue.add(field);
            while (!queue.isEmpty()) {
                var key=queue.removeFirst();
                if (!seen.add(key)) continue;
                var links=graph.get(key);
                if (links==null || links.contains(field)) throw invalid();
                queue.addAll(links);
                if (hashes.containsKey(key)) inputs.put(key,hashes.get(key));
            }
            String digest=ScopeRepository.digest(inputs);
            inputs.remove(field);
            result.put(field,new ScopeOffers.Dependency(List.copyOf(inputs.keySet()),digest));
        }
        return result;
    }

    private static ApiException invalid() {return new ApiException(ErrorCode.INVALID_REQUEST);}
}
