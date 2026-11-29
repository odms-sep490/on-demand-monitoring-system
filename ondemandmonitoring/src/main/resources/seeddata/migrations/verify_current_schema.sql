-- CURRENT Order 1:N schema; read-only post-bootstrap verification.
-- psql -v ON_ERROR_STOP=1 -f verify_current_schema.sql
-- No DDL, data writes, backfill or lifecycle commands.
BEGIN READ ONLY;
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema='public'
        AND table_name='missions' AND column_name='planning_finalized_at' AND data_type='timestamp with time zone') THEN
        RAISE EXCEPTION 'Mission permit lead-time anchor is missing';
    END IF;
END $$;
SET LOCAL search_path = public, pg_catalog;
DO $$ DECLARE e record; actual text; keys text[]; predicate text; meta record; BEGIN
    FOREACH actual IN ARRAY ARRAY['postgis','vector','btree_gist'] LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_extension WHERE extname=actual AND extnamespace='public'::regnamespace)
            THEN RAISE EXCEPTION 'Required public extension missing: %',actual; END IF;
    END LOOP;
    FOR e IN SELECT * FROM (VALUES ('missions','order_id'),
        ('mission_checklist_executions','order_checklist_item_id')) AS forbidden(table_name,column_name) LOOP
        IF EXISTS (SELECT 1 FROM pg_index i JOIN pg_attribute a ON a.attrelid=i.indrelid
            AND a.attnum=i.indkey[0] WHERE i.indrelid=to_regclass('public.'||e.table_name)
            AND i.indisunique AND i.indnkeyatts=1 AND a.attname=e.column_name) THEN
            RAISE EXCEPTION 'Forbidden legacy uniqueness: %.%',e.table_name,e.column_name;
        END IF;
    END LOOP;
    IF to_regclass('public.uk_mission_direct_replacement') IS NOT NULL
        OR to_regclass('public.uk_resource_time_locks_resource_mission') IS NOT NULL THEN
        RAISE EXCEPTION 'Obsolete global replacement/reservation index exists';
    END IF;
    FOR e IN SELECT * FROM (VALUES
        ('services','ck_services_base_price_positive','c'),
        ('order_execution_plans','ck_order_execution_plan','c'),
        ('missions','ck_mission_foundation','c'),
        ('missions','uk_mission_id_order','u'),
        ('order_checklist_items','uk_checklist_item_id_order','u'),
        ('order_checklist_items','ck_snapshot_evidence_policy','c'),
        ('order_checklist_items','ck_order_checklist_pricing_snapshot','c'),
        ('order_checklist_items','ck_order_checklist_manager_quote','c'),
        ('services','ck_services_default_price','c'),
        ('checklist_definitions','ck_checklist_pricing','c'),
        ('checklist_device_requirements','uk_checklist_device_requirement','u'),
        ('mission_template_items','uk_mission_template_item','u'),
        ('service_checklists','ck_service_checklist_overrides','c'),
        ('pricing_rules','ck_pricing_rule_media','c'),
        ('mission_checklist_assignments','uk_assignment_identity','u'),
        ('mission_checklist_assignments','ck_assignment_shape','c'),
        ('mission_checklist_executions','uk_execution_assignment','u'),
        ('mission_checklist_executions','uk_execution_id_mission','u'),
        ('drone_media','uk_media_id_mission','u'),
        ('mission_checklist_evidence','ck_evidence_detach','c'),
        ('mission_results','ck_result_approval_status','c'),
        ('resource_time_locks','ex_resource_reservation_window','x'),
        ('resource_time_locks','ck_resource_reservation_window_valid','c')
    ) AS required(table_name,constraint_name,constraint_type) LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid=to_regclass('public.'||e.table_name)
            AND conname=e.constraint_name AND contype::text=e.constraint_type AND convalidated) THEN
            RAISE EXCEPTION 'Missing/invalid constraint: %.%',e.table_name,e.constraint_name;
        END IF;
    END LOOP;
    FOR e IN SELECT * FROM (VALUES
        ('missions','fk_mission_replaces_order','FOREIGN KEY (replaces_mission_id, order_id) REFERENCES missions(id, order_id) ON DELETE RESTRICT'),
        ('mission_checklist_assignments','fk_assignment_mission_order','FOREIGN KEY (mission_id, order_id) REFERENCES missions(id, order_id) ON DELETE RESTRICT'),
        ('mission_checklist_assignments','fk_assignment_item_order','FOREIGN KEY (order_checklist_item_id, order_id) REFERENCES order_checklist_items(id, order_id) ON DELETE RESTRICT'),
        ('mission_checklist_executions','fk_execution_assignment_identity','FOREIGN KEY (mission_checklist_assignment_id, mission_id, order_id, order_checklist_item_id) REFERENCES mission_checklist_assignments(id, mission_id, order_id, order_checklist_item_id) ON DELETE RESTRICT'),
        ('mission_checklist_executions','fk_execution_mission_order','FOREIGN KEY (mission_id, order_id) REFERENCES missions(id, order_id)'),
        ('mission_checklist_executions','fk_execution_item_order','FOREIGN KEY (order_checklist_item_id, order_id) REFERENCES order_checklist_items(id, order_id)'),
        ('mission_checklist_evidence','fk_evidence_execution_mission','FOREIGN KEY (mission_checklist_execution_id, mission_id) REFERENCES mission_checklist_executions(id, mission_id) ON DELETE RESTRICT'),
        ('mission_checklist_evidence','fk_evidence_media_mission','FOREIGN KEY (media_asset_id, mission_id) REFERENCES drone_media(id, mission_id) ON DELETE RESTRICT'),
        ('mission_checklist_evidence','fk_evidence_attached_user','FOREIGN KEY (attached_by) REFERENCES users(id) ON DELETE RESTRICT'),
        ('mission_checklist_evidence','fk_evidence_detached_user','FOREIGN KEY (detached_by) REFERENCES users(id) ON DELETE RESTRICT')
        ,('checklist_device_requirements','fk_checklist_device_requirement_checklist','FOREIGN KEY (checklist_definition_id) REFERENCES checklist_definitions(id)')
        ,('checklist_device_requirements','fk_checklist_device_requirement_type','FOREIGN KEY (device_type_id) REFERENCES device_types(id)')
        ,('mission_templates','fk_mission_template_service','FOREIGN KEY (service_id) REFERENCES services(id)')
        ,('mission_template_items','fk_mission_template_item_template','FOREIGN KEY (mission_template_id) REFERENCES mission_templates(id)')
        ,('mission_template_items','fk_mission_template_item_checklist','FOREIGN KEY (checklist_definition_id) REFERENCES checklist_definitions(id)')
    ) AS expected(table_name,constraint_name,definition) LOOP
        SELECT pg_get_constraintdef(oid) INTO actual FROM pg_constraint
            WHERE conrelid=to_regclass('public.'||e.table_name)
            AND conname=e.constraint_name AND contype='f' AND convalidated;
        IF actual IS DISTINCT FROM e.definition THEN
            RAISE EXCEPTION 'Composite FK drift: %.% (actual: %)',e.table_name,e.constraint_name,actual;
        END IF;
    END LOOP;
    FOR e IN SELECT * FROM (VALUES
        ('uk_checklist_seed_code','checklist_definitions','seed_code',true,''),
        ('uk_assignment_active_pair','mission_checklist_assignments','mission_id,order_checklist_item_id',true,'removed_atisnull'),
        ('ix_assignment_mission_order','mission_checklist_assignments','mission_id,display_order,id',false,''),
        ('ix_assignment_coverage','mission_checklist_assignments','order_id,order_checklist_item_id',false,''),
        ('ix_mission_order_schedule','missions','order_id,scheduled_start_at,id',false,''),
        ('ix_execution_mission','mission_checklist_executions','mission_id',false,''),
        ('uk_evidence_active_pair','mission_checklist_evidence','mission_checklist_execution_id,media_asset_id',true,'detached_atisnull'),
        ('ix_evidence_mission_execution','mission_checklist_evidence','mission_id,mission_checklist_execution_id',false,''),
        ('ix_evidence_media','mission_checklist_evidence','media_asset_id',false,''),
        ('uk_mission_active_direct_replacement','missions','replaces_mission_id',true,'replaces_mission_idisnotnullandstatus<>''cancelled'''),
        ('uk_mission_device_assignment_current_main','mission_device_assignments','mission_id',true,'is_current=trueanddevice_role=''main'''),
        ('uk_resource_reservation_active_pair','resource_time_locks','resource_id,mission_id',true,'released_atisnull'),
        ('ix_resource_reservation_active_window','resource_time_locks','resource_id,start_time,end_time',false,'released_atisnull'),
        ('ix_order_checklist_order','order_checklist_items','order_id,display_order,id',false,'')
        ,('ix_checklist_device_requirement_checklist','checklist_device_requirements','checklist_definition_id',false,'')
        ,('ix_checklist_device_requirement_type','checklist_device_requirements','device_type_id',false,'')
        ,('ix_mission_template_service','mission_templates','service_id',false,'')
        ,('ix_mission_template_item_template','mission_template_items','mission_template_id',false,'')
        ,('ix_mission_template_item_checklist','mission_template_items','checklist_definition_id',false,'')
    ) AS expected(index_name,table_name,column_names,is_unique,predicate) LOOP
        SELECT i.*,am.amname INTO meta FROM pg_index i
            JOIN pg_class c ON c.oid=i.indexrelid JOIN pg_am am ON am.oid=c.relam
            WHERE i.indexrelid=to_regclass('public.'||e.index_name)
            AND i.indrelid=to_regclass('public.'||e.table_name);
        IF NOT FOUND OR NOT meta.indisvalid OR NOT meta.indisready
            OR meta.indisunique IS DISTINCT FROM e.is_unique OR meta.amname <> 'btree'
            OR meta.indnkeyatts <> meta.indnatts THEN
            RAISE EXCEPTION 'Index missing/invalid: %',e.index_name;
        END IF;
        SELECT array_agg(pg_get_indexdef(meta.indexrelid,n,false) ORDER BY n) INTO keys
            FROM generate_series(1,meta.indnkeyatts) n;
        predicate := lower(regexp_replace(replace(COALESCE(pg_get_expr(meta.indpred,meta.indrelid),''),
            '::text',''),'[()[:space:]]','','g'));
        IF keys IS DISTINCT FROM string_to_array(e.column_names,',') OR predicate IS DISTINCT FROM e.predicate THEN
            RAISE EXCEPTION 'Index keys/predicate drift: %',e.index_name;
        END IF;
    END LOOP;
    FOR e IN SELECT * FROM (VALUES
        ('missions','order_id','orders'),('mission_results','mission_id','missions'),
        ('mission_device_assignments','mission_id','missions'),('mission_device_assignments','device_id','devices'),
        ('order_checklist_items','order_id','orders')
    ) AS required(table_name,column_name,parent_name) LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_constraint c JOIN pg_attribute a ON a.attrelid=c.conrelid
            AND c.conkey=ARRAY[a.attnum] WHERE c.conrelid=to_regclass('public.'||e.table_name)
            AND a.attname=e.column_name AND a.attnotnull AND c.contype='f' AND c.convalidated
            AND c.confrelid=to_regclass('public.'||e.parent_name)) THEN
            RAISE EXCEPTION 'Mandatory ownership FK missing: %.%',e.table_name,e.column_name;
        END IF;
    END LOOP;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint c JOIN pg_attribute a ON a.attrelid=c.conrelid
        AND c.conkey=ARRAY[a.attnum] WHERE c.conrelid='public.mission_results'::regclass
        AND c.contype='u' AND c.convalidated AND a.attname='mission_id') THEN
        RAISE EXCEPTION 'MissionResult 1:0..1 uniqueness missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.mission_checklist_executions'::regclass
        AND attname='mission_checklist_assignment_id' AND attnotnull) THEN
        RAISE EXCEPTION 'Execution assignment link must be NOT NULL';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.mission_templates'::regclass
        AND attname='scope_label' AND attnotnull
        AND format_type(atttypid,atttypmod)='character varying(255)') THEN
        RAISE EXCEPTION 'Mission template scope_label must be varchar(255) NOT NULL';
    END IF;
    IF EXISTS (SELECT 1 FROM mission_template_items item
        JOIN mission_templates template ON template.id=item.mission_template_id
        GROUP BY template.service_id,item.checklist_definition_id HAVING count(*) > 1) THEN
        RAISE EXCEPTION 'Checklist overlap exists between mission templates of the same service';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.order_checklist_items'::regclass
        AND attname='required_evidence_type' AND attnotnull
        AND format_type(atttypid,atttypmod)='character varying(30)') THEN
        RAISE EXCEPTION 'Order checklist required_evidence_type missing/invalid';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.pricing_rules'::regclass
        AND attname='checklist_definition_id'
        AND format_type(atttypid,atttypmod)='character varying(36)') THEN
        RAISE EXCEPTION 'Pricing rule checklist target missing/invalid';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.order_checklist_items'::regclass
        AND attname='pricing_status' AND attnotnull
        AND format_type(atttypid,atttypmod)='character varying(40)') THEN
        RAISE EXCEPTION 'Order checklist pricing_status missing/invalid';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='public.order_checklist_items'::regclass
        AND conname='ck_snapshot_evidence_policy' AND contype='c' AND convalidated
        AND pg_get_constraintdef(oid) LIKE '%evidence_policy_version%'
        AND pg_get_constraintdef(oid) LIKE '%required_evidence_type%'
        AND pg_get_constraintdef(oid) LIKE '%minimum_evidence_count%'
        AND pg_get_constraintdef(oid) LIKE '%IMAGE_OR_VIDEO%') THEN
        RAISE EXCEPTION 'Versioned configurable checklist evidence policy constraint missing';
    END IF;
    SELECT pg_get_constraintdef(oid) INTO actual FROM pg_constraint
        WHERE conrelid='public.resource_time_locks'::regclass AND conname='ex_resource_reservation_window';
    IF actual IS DISTINCT FROM 'EXCLUDE USING gist (resource_id WITH =, tstzrange(start_time, end_time, ''[)''::text) WITH &&) WHERE ((released_at IS NULL))' THEN
        RAISE EXCEPTION 'Reservation exclusion must use active half-open windows';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.resource_reservation_mutex'::regclass
        AND attname='resource_id' AND attnotnull AND format_type(atttypid,atttypmod)='character varying(100)')
        OR NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='public.resource_reservation_mutex'::regclass AND contype='p') THEN
        RAISE EXCEPTION 'Resource reservation mutex missing/invalid';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='public.media_upload_failure_events'::regclass
        AND conname='uk_media_upload_failure_event' AND contype='u' AND convalidated
        AND pg_get_constraintdef(oid) LIKE '%event_key%') THEN
        RAISE EXCEPTION 'Upload failure event idempotency key missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.media_upload_failure_events'::regclass
        AND attname='category' AND attnotnull
        AND format_type(atttypid,atttypmod)='character varying(40)') THEN
        RAISE EXCEPTION 'Upload failure event category must be NOT NULL varchar(40)';
    END IF;
    FOREACH actual IN ARRAY ARRAY['id','mission_id','media_id','attempt_id'] LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.media_upload_failure_events'::regclass
            AND attname=actual AND NOT attisdropped AND attnotnull
            AND format_type(atttypid,atttypmod)='character varying(255)') THEN
            RAISE EXCEPTION 'Upload failure event % must be NOT NULL varchar(255)', actual;
        END IF;
    END LOOP;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='public.media_upload_failure_events'::regclass
        AND conname='ck_upload_failure_category' AND contype='c' AND convalidated
        AND pg_get_constraintdef(oid) LIKE '%TRANSFER_FAILED%'
        AND pg_get_constraintdef(oid) LIKE '%TRANSFER_ACK_LOST%') THEN
        RAISE EXCEPTION 'Upload failure category check missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.media_upload_attempts'::regclass
        AND attname='upload_channel' AND attnotnull
        AND format_type(atttypid,atttypmod)='character varying(30)')
        OR NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.media_upload_attempts'::regclass
        AND attname='uploaded_by' AND NOT attisdropped
        AND format_type(atttypid,atttypmod)='character varying(255)') THEN
        RAISE EXCEPTION 'Media upload attempt channel/actor columns missing or invalid';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='public.media_upload_attempts'::regclass
        AND conname='ck_media_upload_channel' AND contype='c' AND convalidated
        AND pg_get_constraintdef(oid) LIKE '%FLIGHT_CONTROLLER%'
        AND pg_get_constraintdef(oid) LIKE '%STAFF_FILE%') THEN
        RAISE EXCEPTION 'Media upload channel constraint missing';
    END IF;
    FOR meta IN SELECT * FROM (VALUES
        ('mission_inspection_correction_items','rejection_snapshot','jsonb'),
        ('mission_inspection_correction_events','rejection_snapshot','jsonb'),
        ('media_capture_metadata','inspection_correction_id','character varying(255)'),
        ('media_capture_metadata','capture_time_source','character varying(30)'),
        ('media_capture_metadata','capture_time_zone','character varying(40)'),
        ('media_capture_metadata','metadata_captured_at','timestamp with time zone'),
        ('media_capture_metadata','metadata_time_zone','character varying(40)'),
        ('media_capture_metadata','capture_time_confirmed_by','character varying(255)'),
        ('media_capture_metadata','capture_time_confirmed_at','timestamp with time zone'),
        ('media_capture_metadata','capture_time_confirmation_reason','character varying(500)'),
        ('media_derivatives','derivative_status','character varying(24)'),
        ('media_derivatives','thumbnail_key','character varying(1000)'),
        ('media_derivatives','preview_key','character varying(1000)'),
        ('media_derivatives','thumbnail_size_bytes','bigint'),
        ('media_derivatives','preview_size_bytes','bigint'),
        ('media_derivatives','derivative_attempt_count','integer'),
        ('media_derivatives','derivative_processed_at','timestamp with time zone'),
        ('media_derivatives','derivative_error_code','character varying(80)')) AS fields(table_name,name,data_type) LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid=to_regclass('public.'||meta.table_name)
            AND attname=meta.name AND NOT attisdropped
            AND (format_type(atttypid,atttypmod)=meta.data_type
                OR (meta.data_type='timestamp with time zone' AND atttypid='timestamptz'::regtype))) THEN
            RAISE EXCEPTION 'Missing/invalid media detail column %.%', meta.table_name, meta.name;
        END IF;
    END LOOP;
    FOREACH actual IN ARRAY ARRAY['media_capture_metadata','media_derivatives'] LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid=to_regclass('public.'||actual)
            AND attname='version' AND format_type(atttypid,atttypmod)='bigint' AND attnotnull AND NOT attisdropped)
           OR NOT EXISTS (SELECT 1 FROM pg_constraint c JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attname='media_id'
                WHERE c.conrelid=to_regclass('public.'||actual) AND c.contype='p' AND c.conkey=ARRAY[a.attnum]::smallint[])
           OR NOT EXISTS (SELECT 1 FROM pg_constraint c JOIN pg_attribute a ON a.attrelid=c.conrelid AND a.attname='media_id'
                JOIN pg_attribute parent ON parent.attrelid=c.confrelid AND parent.attname='id'
                WHERE c.conrelid=to_regclass('public.'||actual) AND c.contype='f'
                AND c.confrelid='public.drone_media'::regclass AND c.convalidated
                AND c.conkey=ARRAY[a.attnum]::smallint[] AND c.confkey=ARRAY[parent.attnum]::smallint[]) THEN
            RAISE EXCEPTION 'Media detail shared identity/version/FK missing: %', actual;
        END IF;
    END LOOP;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='public.media_capture_metadata'::regclass
        AND conname='ck_media_capture_time_source' AND convalidated) OR NOT EXISTS
        (SELECT 1 FROM pg_constraint WHERE conrelid='public.media_derivatives'::regclass
        AND conname='ck_media_derivative_state' AND convalidated) THEN
        RAISE EXCEPTION 'Media detail invariant checks missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='public.media_capture_metadata'::regclass
        AND conname='fk_capture_metadata_correction' AND contype='f'
        AND confrelid='public.mission_inspection_corrections'::regclass AND convalidated) THEN
        RAISE EXCEPTION 'Media dossier upload context FK missing';
    END IF;
    IF EXISTS (SELECT 1 FROM drone_media m LEFT JOIN media_derivatives d ON d.media_id=m.id WHERE d.media_id IS NULL) THEN
        RAISE EXCEPTION 'Media detail invariant violated: every media asset must own a derivative row';
    END IF;
    -- Contract tables and ordinary constraints are created by Hibernate, not a separate migration.
    IF to_regclass('public.order_contracts') IS NULL OR to_regclass('public.contract_submissions') IS NULL OR to_regclass('public.contract_cancellations') IS NULL THEN
        RAISE EXCEPTION 'Order contract schema missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='invoices'
        AND column_name='contract_required' AND data_type='boolean' AND is_nullable='NO')
        OR NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='invoices'
        AND column_name='contract_confirmed_at' AND data_type='timestamp with time zone')
        OR NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='invoices'
        AND column_name='contract_submitted_at' AND data_type='timestamp with time zone') THEN
        RAISE EXCEPTION 'Invoice contract gate schema missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='order_contracts'
        AND column_name='quote_id' AND is_nullable='NO') OR NOT EXISTS
        (SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='order_contracts'
        AND column_name='invoice_id' AND is_nullable='YES') THEN
        RAISE EXCEPTION 'Contract must bind a quote before invoice creation';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='order_contracts'
        AND column_name='submission_revision' AND is_nullable='NO') OR NOT EXISTS
        (SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='contract_submissions'
        AND column_name='cleanup_attempts' AND is_nullable='NO') OR NOT EXISTS
        (SELECT 1 FROM information_schema.columns WHERE table_schema='public' AND table_name='contract_submissions'
        AND column_name='document_deleted_at') THEN
        RAISE EXCEPTION 'Signed contract replacement/cleanup schema missing';
    END IF;
    -- Hibernate may generate the OneToOne unique constraint name; verify its actual column.
    IF NOT EXISTS (SELECT 1 FROM pg_constraint c JOIN pg_attribute a ON a.attrelid=c.conrelid
        AND a.attname='invoice_id' WHERE c.conrelid='public.order_contracts'::regclass
        AND c.contype='u' AND c.conkey=ARRAY[a.attnum]::smallint[] AND c.convalidated) THEN
        RAISE EXCEPTION 'Contract invoice uniqueness missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint c JOIN pg_attribute a ON a.attrelid=c.conrelid
        AND a.attname='quote_id' WHERE c.conrelid='public.order_contracts'::regclass
        AND c.contype='u' AND c.conkey=ARRAY[a.attnum]::smallint[] AND c.convalidated) THEN
        RAISE EXCEPTION 'Contract quote uniqueness missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint c JOIN pg_attribute a ON a.attrelid=c.conrelid
        AND a.attname='order_id' WHERE c.conrelid='public.contract_cancellations'::regclass
        AND c.contype='u' AND c.conkey=ARRAY[a.attnum]::smallint[] AND c.convalidated) THEN
        RAISE EXCEPTION 'Contract cancellation Order uniqueness missing';
    END IF;
    FOR e IN SELECT * FROM (VALUES
        ('contract_cancellations','uk_contract_cancellation_request','u'),
        ('contract_cancellations','ck_contract_cancellation_state','c'),
        ('order_contracts','uk_contract_number','u'),
        ('order_contracts','ck_order_contract_state','c'),
        ('contract_submissions','uk_contract_submission_number','u'),
        ('contract_submissions','ck_contract_submission_state','c')
    ) AS required(table_name,constraint_name,constraint_type) LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid=to_regclass('public.'||e.table_name)
            AND conname=e.constraint_name AND contype::text=e.constraint_type AND convalidated) THEN
            RAISE EXCEPTION 'Contract constraint missing: %.%',e.table_name,e.constraint_name;
        END IF;
    END LOOP;
    IF to_regclass('public.mission_inspection_corrections') IS NULL
       OR to_regclass('public.mission_inspection_correction_items') IS NULL
       OR to_regclass('public.mission_inspection_correction_events') IS NULL THEN
        RAISE EXCEPTION 'Inspection correction schema missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='public.mission_inspection_corrections'::regclass
        AND conname='uk_inspection_correction_active' AND contype='u' AND convalidated)
       OR NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conrelid='public.mission_inspection_corrections'::regclass
        AND conname='ck_inspection_correction_state' AND contype='c' AND convalidated) THEN
        RAISE EXCEPTION 'Inspection correction active-request invariant missing';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.missions'::regclass
        AND attname='scheduled_start_at' AND NOT attisdropped AND NOT attnotnull
        AND format_type(atttypid, NULL)='timestamp with time zone')
       OR NOT EXISTS (SELECT 1 FROM pg_attribute WHERE attrelid='public.missions'::regclass
        AND attname='scheduled_end_at' AND NOT attisdropped AND NOT attnotnull
        AND format_type(atttypid, NULL)='timestamp with time zone') THEN
        RAISE EXCEPTION 'Mission schedule columns must exist and allow NULL for unscheduled draft missions';
    END IF;
    RAISE NOTICE 'Current Order/Mission schema verification PASS';
END $$;
SELECT extname,extversion FROM pg_extension WHERE extname IN ('postgis','vector','btree_gist') ORDER BY extname;
SELECT tablename,indexname,indexdef FROM pg_indexes WHERE schemaname='public'
    AND indexname IN ('uk_mission_creation_command','uk_mission_active_direct_replacement',
        'uk_mission_device_assignment_current_main','ex_resource_reservation_window','uk_evidence_active_pair')
    ORDER BY indexname;
COMMIT;

-- Read-only orphan cleanup audit.
SELECT id, media_status, storage_status, orphan_cleanup_requested_at, orphan_cleanup_claimed_at
FROM drone_media WHERE orphan_cleanup_requested_at IS NOT NULL;
