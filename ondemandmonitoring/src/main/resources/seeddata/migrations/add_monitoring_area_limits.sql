ALTER TABLE public.review_region_policies
    ADD COLUMN IF NOT EXISTS min_monitoring_area_m2 bigint NOT NULL DEFAULT 25,
    ADD COLUMN IF NOT EXISTS max_monitoring_area_m2 bigint NOT NULL DEFAULT 1000000;
ALTER TABLE public.order_flight_area_reviews
    ADD COLUMN IF NOT EXISTS monitoring_area_warning varchar(40);
