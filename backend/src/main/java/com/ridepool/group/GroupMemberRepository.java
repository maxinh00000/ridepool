package com.ridepool.group;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface GroupMemberRepository extends JpaRepository<GroupMember, GroupMember.Key> {

    @Query("select m from GroupMember m where m.id.groupId = :groupId order by m.joinedAt")
    List<GroupMember> findByGroup(UUID groupId);

    @Query("select m from GroupMember m where m.id.groupId = :groupId and m.userId = :userId")
    Optional<GroupMember> findByGroupAndUser(UUID groupId, UUID userId);

    @Query("select count(m) > 0 from GroupMember m where m.id.groupId = :groupId and m.userId = :userId")
    boolean isMember(UUID groupId, UUID userId);

    @Query("select m.id.groupId from GroupMember m where m.userId = :userId")
    List<UUID> groupIdsOfUser(UUID userId);
}
