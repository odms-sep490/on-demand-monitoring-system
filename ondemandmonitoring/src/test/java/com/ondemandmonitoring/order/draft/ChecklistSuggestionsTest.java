package com.ondemandmonitoring.order.draft;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.ondemandmonitoring.order.draft.ChecklistSuggestionProvider.*;

class ChecklistSuggestionsTest {
  @Test void rejectsMalformedOrUntrustedSuggestions() {
    var raw=new Mock().suggest(new Input("STANDARD",List.of("Mái"),2,0,0,1)).content();
    assertEquals(2,ChecklistSuggestions.validate(raw).guidance().executionSteps().size());
    for(String unsafe:List.of(raw+"{}",raw.replace("Mái","<img>"),raw.replace("Mái","https://bad"),
        raw.replace("Mái","x".repeat(5000)),raw.replaceFirst("\\{","{\"approve\":true,"),
        raw.replaceFirst("\\{","{\"criteria\":\"duplicate\","),"{}","null","bad")) {
      assertThrows(RuntimeException.class,()->ChecklistSuggestions.validate(unsafe));
    }
  }

  @Test void parsesOptionalTokenCountsAndRefusesTruncatedProviderOutput() {
    var reply=OpenRouter.parse("""
        {"choices":[{"finish_reason":"stop","message":{"content":"{}"}}],
         "usage":{"prompt_tokens":123,"completion_tokens":34}}
        """);
    assertEquals(123,reply.inputTokens());
    assertEquals(34,reply.outputTokens());
    var truncated=OpenRouter.parse("""
        {"choices":[{"finish_reason":"length","message":{"content":"partial"}}]}
        """);
    assertTrue(truncated.content().isEmpty());
    assertNull(truncated.inputTokens());
  }
}
