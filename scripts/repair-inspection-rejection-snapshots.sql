-- Explicit repair for a local/test correction created before rejection snapshots existed.
-- Back up the selected correction items first. Run with psql -v correction_id=<id> -v ON_ERROR_STOP=1.
-- No file, evidence link, execution status or existing snapshot is changed.
BEGIN;
SET LOCAL lock_timeout = '5s';
-- Recover rejection criteria for correction requests created before snapshots were persisted.
-- Use the original selected media, including detached links; never overwrite a recorded snapshot.
WITH recovered_rejections AS (
    SELECT i.id, jsonb_build_object('reason', i.reason, 'files',
        jsonb_agg(jsonb_build_object('mediaId', m.id, 'mediaType', m.media_type,
            'checksumSha256', m.checksum_sha256) ORDER BY m.id)) AS snapshot
    FROM public.mission_inspection_correction_items i
    JOIN public.mission_inspection_corrections c ON c.id = i.correction_id
    CROSS JOIN LATERAL (SELECT DISTINCT value AS media_id FROM jsonb_array_elements_text(i.media_ids)) selected
    JOIN public.drone_media m ON m.id = selected.media_id AND m.mission_id = c.mission_id
        AND m.media_type IN ('IMAGE', 'VIDEO')
    WHERE i.rejection_snapshot IS NULL AND c.id = :'correction_id' AND c.mode = 'DOSSIER_ADJUSTMENT' AND c.status = 'OPEN'
    GROUP BY i.id, i.reason, i.media_ids
    HAVING count(*) = (SELECT count(DISTINCT value) FROM jsonb_array_elements_text(i.media_ids))
)
UPDATE public.mission_inspection_correction_items i
SET rejection_snapshot = recovered.snapshot
FROM recovered_rejections recovered
WHERE i.id = recovered.id AND i.rejection_snapshot IS NULL;

SELECT execution_id, rejection_snapshot FROM public.mission_inspection_correction_items
WHERE correction_id = :'correction_id';
COMMIT;
