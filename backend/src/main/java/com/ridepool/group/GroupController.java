package com.ridepool.group;

import com.ridepool.group.GroupDtos.GroupDetail;
import com.ridepool.group.GroupDtos.GroupSummary;
import com.ridepool.group.GroupDtos.TripRef;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/groups")
public class GroupController {

    private final GroupService service;

    public GroupController(GroupService service) {
        this.service = service;
    }

    /** Start a new group with one of my pending trips. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public GroupDetail create(@Valid @RequestBody TripRef body) {
        return service.createFromTrip(body.tripId());
    }

    /** Open groups my trip could join, best match first. */
    @GetMapping("/suggestions")
    public List<GroupSummary> suggestions(@RequestParam UUID tripId) {
        return service.suggestionsFor(tripId);
    }

    @PostMapping("/{groupId}/join")
    public GroupDetail join(@PathVariable UUID groupId, @Valid @RequestBody TripRef body) {
        return service.join(groupId, body.tripId());
    }

    @PostMapping("/{groupId}/leave")
    public GroupSummary leave(@PathVariable UUID groupId) {
        return service.leave(groupId);
    }

    /** Confirm my seat before the deadline. When everyone has confirmed, the group locks. */
    @PostMapping("/{groupId}/confirm")
    public GroupDetail confirm(@PathVariable UUID groupId) {
        return service.confirm(groupId);
    }

    @GetMapping("/mine")
    public List<GroupSummary> mine() {
        return service.mine();
    }

    @GetMapping("/{groupId}")
    public GroupDetail get(@PathVariable UUID groupId) {
        return service.get(groupId);
    }
}
