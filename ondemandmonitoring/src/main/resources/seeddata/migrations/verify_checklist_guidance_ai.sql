-- P4-16: check the existing audit contract without exporting prompts, IDs or order details.
-- No new assessment tables or changes to retention are needed for transient suggestions.
DO $$
BEGIN
  PERFORM id,trace_id,user_id,user_role,model_code,model_version,prompt_version,feature,
          resource_id,input_ref,output_ref,duration_ms,http_status,inference_device,
          fallback_used,validation_status,security_decision,human_review_status,spans_json,
          version,created_at,updated_at
  FROM ai_execution_audits WHERE false;

  IF EXISTS (
    SELECT 1 FROM ai_execution_audits
    WHERE feature='CHECKLIST_GUIDANCE' AND (
      user_role IS DISTINCT FROM 'MANAGER'
      OR resource_id IS NULL OR input_ref IS NULL
      OR jsonb_typeof(spans_json) IS DISTINCT FROM 'array'
      OR jsonb_typeof(output_ref::jsonb) IS DISTINCT FROM 'object'
      OR (output_ref::jsonb - 'inputTokens' - 'outputTokens') <> '{}'::jsonb
      OR (output_ref::jsonb->>'inputTokens') !~ '^[0-9]+$'
      OR (output_ref::jsonb->>'outputTokens') !~ '^[0-9]+$'
    )
  ) THEN RAISE EXCEPTION 'Invalid checklist suggestion audit metadata'; END IF;
END $$;

SELECT inference_device,validation_status,count(*) AS attempts,
       count(output_ref::jsonb->>'inputTokens') AS measured_inputs,
       sum((output_ref::jsonb->>'inputTokens')::bigint) AS input_tokens,
       sum((output_ref::jsonb->>'outputTokens')::bigint) AS output_tokens
FROM ai_execution_audits
WHERE feature='CHECKLIST_GUIDANCE'
GROUP BY inference_device,validation_status;
