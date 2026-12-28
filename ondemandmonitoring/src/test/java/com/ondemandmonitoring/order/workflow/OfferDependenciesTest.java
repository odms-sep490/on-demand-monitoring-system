package com.ondemandmonitoring.order.workflow;

import com.ondemandmonitoring.common.exception.ApiException;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OfferDependenciesTest {
    private final OfferDependencies graph=new OfferDependencies();

    OfferDependenciesTest(){
        graph.object("campus",null);
        graph.object("house","campus");
        graph.object("lake","campus");
        graph.service("house","a");
        graph.service("house","b");
        graph.service("house","c");
        graph.task("house","shared","b");
        graph.task("house","shared","a");
        graph.task("house","custom",null);
    }

    private ScopeOffers.Line line(String field,String value){
        return new ScopeOffers.Line(field,"Same label","Original",value,"Survey");
    }

    @Test void sharedWorkDependsOnEverySourceAndAncestorButNotSibling(){
        var fields=List.of("address","name/campus","description/house","name/lake","purpose/a",
            "purpose/b","purpose/c","task/house/shared","task/house/custom");
        var lines=new ArrayList<>(fields.stream().map(k->line(k,"New")).toList());
        var first=graph.snapshot(lines);
        var shared=first.get("task/house/shared");
        assertEquals(List.of("address","description/house","name/campus","purpose/a","purpose/b"),shared.parents());
        lines.set(3,line("name/lake","Different"));
        lines.set(6,line("purpose/c","Changed independent service"));
        assertEquals(shared,graph.snapshot(lines).get("task/house/shared"));
        assertNotEquals(first.get("task/house/custom"),graph.snapshot(lines).get("task/house/custom"));
        lines.set(5,line("purpose/b","Changed shared service"));
        assertNotEquals(shared,graph.snapshot(lines).get("task/house/shared"));
        assertEquals(first.get("address"),graph.snapshot(lines).get("address"));
    }

    @Test void orderingDoesNotMatterButAddingOrRemovingParentDoes(){
        var task=line("task/house/shared","Roof");
        var parent=line("name/campus","New campus");
        var first=graph.snapshot(List.of(task,parent));
        assertEquals(first,graph.snapshot(List.of(parent,task)));
        assertNotEquals(first.get(task.field()),graph.snapshot(List.of(task)).get(task.field()));
    }

    @Test void invalidKeysAreNotIndependent(){
        var line=line("address","Value");
        assertThrows(ApiException.class,()->graph.snapshot(List.of(line,line)));
        assertThrows(ApiException.class,()->graph.snapshot(List.of(line("purpose/missing","Value"))));
    }
}
