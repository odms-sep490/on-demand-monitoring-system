package com.ondemandmonitoring.delivery.service;

@FunctionalInterface
public interface PublishedMediaLookup {
    boolean existsByMediaAsset_Id(String mediaId);
}
