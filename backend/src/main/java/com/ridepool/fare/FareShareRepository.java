package com.ridepool.fare;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FareShareRepository extends JpaRepository<FareShare, FareShare.Key> {

    List<FareShare> findByGroupId(UUID groupId);
}
