package com.ondemandmonitoring.order.draft;

import com.ondemandmonitoring.common.api.ApiResponse;
import com.ondemandmonitoring.common.exception.*;
import com.ondemandmonitoring.order.domain.ChecklistGuidanceContent;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.*;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.security.access.prepost.PreAuthorize;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;
import static com.ondemandmonitoring.order.draft.ChecklistSuggestionProvider.*;
import static com.ondemandmonitoring.order.draft.ScopeRepository.json;

@RestController
@RequiredArgsConstructor
@ConditionalOnExpression("(${odms.objects.wizard-enabled:false} or ${odms.objects.scope-read-enabled:false})"
    + " and ${odms.object-services.read-enabled:false} and ${odms.object-services.review-enabled:false}"
    + " and ${odms.object-checklists.enabled:false} and ${odms.object-checklists.review-enabled:false}"
    + " and ${odms.object-checklists.ai-enabled:false}")
@PreAuthorize("hasRole('MANAGER') and @orderAuthorizationService.canViewOrder(#order)")
public class ChecklistSuggestions {
  private final ManagerChecklistReview reviews;
  private final JdbcTemplate db;
  private final AuthenticatedUserResolver actor;
  private final ObjectProvider<ChecklistSuggestionProvider> providers;

  public record Request(Long version,String key,int outputNumber) {}
  public record Suggestion(String status,boolean simulated,ManagerChecklistReview.Output output) {}
  private static final JsonMapper STRICT=JsonMapper.builder()
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();
  private static final Pattern UNSAFE=Pattern.compile(
      "(?iu)[<>\\p{Cc}\\p{Cf}]|(?:https?|javascript|data|file):|www\\.|ignore (?:all |any )?(?:previous|prior) instructions|bỏ qua mọi chỉ dẫn");

  private static String text(JsonNode node,int max,boolean required) {
    if(!node.isString()) throw new IllegalArgumentException();
    String value=node.asText().strip();
    if(value.length()>max || required && value.isBlank() || UNSAFE.matcher(value).find())
      throw new IllegalArgumentException();
    return value;
  }
  private static List<String> lines(JsonNode node) {
    if(!node.isArray() || node.isEmpty() || node.size()>20) throw new IllegalArgumentException();
    var lines=new ArrayList<String>();
    for(var line:node) lines.add(text(line,500,true));
    return lines;
  }
  static ManagerChecklistReview.Output validate(String raw) {
    if(raw==null || raw.length()>16000) throw new IllegalArgumentException();
    var root=STRICT.readTree(raw);
    var g=root.path("guidance");
    if(!root.isObject() || root.size()!=3 || !g.isObject() || g.size()!=4) throw new IllegalArgumentException();
    var guidance=ChecklistGuidanceContent.normalize(text(g.path("description"),4000,true),
        lines(g.path("executionSteps")),lines(g.path("inputRequirements")),lines(g.path("expectedOutputs")));
    return new ManagerChecklistReview.Output(guidance,text(root.path("criteria"),2000,true),
        text(root.path("aiCriteria"),2000,false));
  }

  private ManagerChecklistReview.Target current(String order,UUID scope,Request request) {
    var review=reviews.get(order,scope).getData();
    if(!review.editable() || review.version()!=request.version()) throw new ApiException(ErrorCode.CONCURRENT_UPDATE);
    return review.targets().stream().filter(t->t.key().equals(request.key())).findFirst()
        .orElseThrow(()->new ApiException(ErrorCode.RESOURCE_NOT_FOUND));
  }

  private static int count(Object n) { return n instanceof Number number?number.intValue():0; }

  private Input input(UUID scope,ManagerChecklistReview.Target target,int output) {
    var names=db.queryForList("""
        select distinct v.title_vi from order_checklist_item_sources s
        join checklist_definition_versions v on v.code=s.code and v.revision=(s.original->>'definitionRevision')::int
        where s.scope_id=? and 'ITEM:'||s.item_key=? order by v.title_vi limit 5
        """,String.class,scope,target.key());
    var data=target.original();
    return new Input(target.risk(),names,count(data.get("images")),count(data.get("videos")),
        data.get("points") instanceof List<?> points?points.size():0,output);
  }

  @PostMapping("/api/orders/{order}/scope-revisions/{scope}/checklist-review/suggestions")
  public ApiResponse<Suggestion> suggest(@PathVariable String order,@PathVariable UUID scope,@RequestBody Request request) {
    if(request.version()==null || request.key()==null || request.key().length()>128
        || request.outputNumber()<1 || request.outputNumber()>10) throw new ApiException(ErrorCode.INVALID_REQUEST);
    var target=current(order,scope,request);
    var provider=providers.getIfAvailable();
    if(provider==null) return ApiResponse.ok(new Suggestion("UNAVAILABLE",false,null));
    var input=input(scope,target,request.outputNumber());
    long start=System.nanoTime();
    String status="UNAVAILABLE";
    Reply reply=null;
    ManagerChecklistReview.Output result=null;
    // Both permission checks run outside the provider call. Never hold a DB transaction over HTTP.
    try {
      reply=provider.suggest(input);
      result=validate(reply.content());
      status="OK";
    } catch(HttpTimeoutException ex) {
      status="TIMEOUT";
    } catch(InterruptedException ex) {
      Thread.currentThread().interrupt();
    } catch(IOException ex) {
      status="UNAVAILABLE";
    } catch(RuntimeException ex) {
      status="INVALID";
    }
    current(order,scope,request);
    int duration=(int)((System.nanoTime()-start)/1_000_000L);
    var usage=new TreeMap<String,Integer>();
    if(reply!=null) {
      if(reply.inputTokens()!=null && reply.inputTokens()>=0) usage.put("inputTokens",reply.inputTokens());
      if(reply.outputTokens()!=null && reply.outputTokens()>=0) usage.put("outputTokens",reply.outputTokens());
    }
    // The generic admin audit writer sets APPROVED. A suggestion has no human decision yet.
    var id=UUID.randomUUID().toString();
    String model=provider.model();
    db.update("""
        insert into ai_execution_audits(id,trace_id,user_id,user_role,model_code,model_version,prompt_version,
          feature,resource_id,input_ref,output_ref,duration_ms,http_status,inference_device,fallback_used,
          validation_status,security_decision,human_review_status,spans_json,version,created_at,updated_at)
        values(?,?,?,'MANAGER',?,'v1','v1','CHECKLIST_GUIDANCE',?,?,?,?,?,?,?,?,
          ?,'PENDING',?::jsonb,0,now(),now())
        """,id,"AI-"+id,actor.getCurrentUserId(),model!=null && model.matches("[a-zA-Z0-9_./:-]{1,80}")?model:"unconfigured",
        scope.toString(),request.version()+"/"+request.key()+"/"+request.outputNumber(),json(usage),duration,
        switch(status) { case "OK" -> 200; case "TIMEOUT" -> 504; case "INVALID" -> 422; default -> 503; },
        provider.simulated()?"MOCK":"REMOTE",result==null,result==null?"FAILED":"PASSED",
        "INVALID".equals(status)?"BLOCK":"ALLOW",
        json(List.of(Map.of("name","checklist-guidance","durationMs",duration,"status",status))));
    return ApiResponse.ok(new Suggestion(status,provider.simulated(),result));
  }
}
