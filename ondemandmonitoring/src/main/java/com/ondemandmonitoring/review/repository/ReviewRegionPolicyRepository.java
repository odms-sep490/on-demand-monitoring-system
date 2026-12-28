package com.ondemandmonitoring.review.repository;

import com.ondemandmonitoring.review.domain.ReviewRegionPolicy;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReviewRegionPolicyRepository extends JpaRepository<ReviewRegionPolicy, String> {

    List<ReviewRegionPolicy> findAllByActiveTrueOrderByPriorityDescCodeAsc();

    @org.springframework.data.jpa.repository.Query(
            value = "select ST_Area(cast(ST_GeomFromText(?1,4326) as geography))", nativeQuery = true)
    double measureSquareMeters(String polygonWkt);

    Optional<ReviewRegionPolicy> findByCode(String code);
}
