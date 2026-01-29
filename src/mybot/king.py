from battlecode26 import *

class King:
    """Manages waypoint assignment, scout tracking, and mine collection."""
    _SPAWN_OFFSETS = [
        (-2, 0), (-1, -1), (-1, 0), (-1, 1), 
        (0, -2), (0, -1), (0, 1), (0, 2), 
        (1, -1), (1, 0), (1, 1), (2, 0)
    ]
    BABY_DEATH_TIMEOUT = 50
    MAX_BABIES = 15
    WAYPOINT_STEP = 7

    def __init__(self):
        if rc.get_map_width() < rc.get_map_height(): # no builtins allowed, workaround
            max_offset = (rc.get_map_width() // 2)
        else:
            max_offset = (rc.get_map_height() // 2)
        self._all_waypoints = self._compute_waypoints(rc.get_location().x, rc.get_location().y, self.WAYPOINT_STEP, max_offset)
        log(f"King: Computed {self._all_waypoints} waypoints")
        
        # Scout management
        self.scouting = set()
        self.scout_waypoint = {}  # scout_id -> (x, y)
        self.scout_reports = {}  # scout_id -> [(x, y), ...]
        
        # All baby tracking (scouts + workers)
        self.baby_last_seen = {}
        self.known_mines = set()
        self.squeak_queue = []

    def _compute_waypoints(self, start_x, start_y, step, max_offset):
        """Generate spiral waypoints around start position."""
        coords = []
        x, y, dx, dy = 0, 0, 0, -step
        w, h = rc.get_map_width(), rc.get_map_height()
        while abs(x) < max_offset + step and abs(y) < max_offset + step:
            gx, gy = start_x + x, start_y + y
            # Skip origin and validate bounds
            if (x != 0 or y != 0) and 0 <= gx < w and 0 <= gy < h:
                if abs(x) <= max_offset and abs(y) <= max_offset:
                    coords.append((gx, gy))
            # Spiral direction changes
            if x == y or (x < 0 and x == -y) or (x > 0 and x == step - y):
                dx, dy = -dy, dx
            x, y = x + dx, y + dy
        return coords

    def get_waypoint(self):
        """Return first unassigned waypoint or False if all assigned."""
        for wp in self._all_waypoints:
            if wp not in self.scouting:
                return wp
        return False

    def should_scout(self):
        """Check if we need more scouts."""
        unscouted = len(self._all_waypoints) - len(self.scouting)
        return unscouted > 0 and len(self.known_mines) < 4

    def _try_spawn_baby(self):
        """Spawn a BABY_RAT and return new_id or None."""
        here = rc.get_location()
        for dx, dy in self._SPAWN_OFFSETS:
            loc = here.translate(dx, dy)
            if rc.can_build_rat(loc):
                rc.build_rat(loc)
                info = rc.sense_robot_at_location(loc)
                self.baby_last_seen[info.id] = rc.get_round_num()
                return info.id
        return None

    def _assign_new_scout(self, scout_id):
        """Assign waypoint to scout. Returns True if successful."""
        wp = self.get_waypoint()
        if not wp:
            return False
        self.scouting.add(wp)
        self.scout_waypoint[scout_id] = wp
        self.baby_last_seen[scout_id] = rc.get_round_num()
        return True

    def _queue_assignment(self, scout_id):
        """Queue waypoint assignment message for scout."""
        wp = self.scout_waypoint[scout_id]
        self.squeak_queue.append(scout_id * 3601 + wp[0] * 60 + wp[1])

    def _check_dead_babies(self):
        """Remove babies that haven't been seen in BABY_DEATH_TIMEOUT rounds."""
        now = rc.get_round_num()
        for baby in rc.sense_nearby_robots():
            self.baby_last_seen[baby.id] = now
        dead_babies = [
            baby_id for baby_id, last_seen in self.baby_last_seen.items()
            if now - last_seen >= self.BABY_DEATH_TIMEOUT
        ]
        
        for baby_id in dead_babies:
            # Clean up scout tracking
            if baby_id in self.scout_waypoint:
                self.scouting.discard(self.scout_waypoint[baby_id])
                del self.scout_waypoint[baby_id]
            
            self.scout_reports.pop(baby_id, None)
            del self.baby_last_seen[baby_id]

    def _process_reports(self):
        """Read scout reports, store mines, and queue reassignments."""
        now = rc.get_round_num()
        
        for msg in rc.read_squeaks(now - 1):
            scout_id = msg.sender_id
            
            # Completed report: encoded waypoint
            if msg.bytes < 0:
                waypoint = (-msg.bytes // 60, -msg.bytes % 60)
                log(f"King: Scout {scout_id} reported waypoint {waypoint}")
                rc.set_indicator_string(f"King: Scout {scout_id} reported waypoint {waypoint}")
                # Store reported mines
                if scout_id in self.scout_reports:
                    for mine in self.scout_reports[scout_id]:
                        if mine not in self.known_mines and len(self.known_mines) < 4:
                            idx = len(self.known_mines)
                            rc.write_shared_array(idx * 2, mine[0])
                            rc.write_shared_array(idx * 2 + 1, mine[1])
                            rc.write_shared_array(8, len(self.known_mines) + 1)
                            self.known_mines.add(mine)
                            log(f"King: Discovered new mine at {mine}")
                    del self.scout_reports[scout_id]
                
                # Mark waypoint as scouted
                if waypoint in self._all_waypoints:
                    self._all_waypoints.remove(waypoint)
                else:
                    log(f"King: Waypoint {waypoint} not found in _all_waypoints")
                self.scouting.discard(waypoint)
                self.scout_waypoint.pop(scout_id, None)
                
                # Reassign scout if needed
                if self.should_scout() and self._assign_new_scout(scout_id):
                    self._queue_assignment(scout_id)
            
            else:
                # Mine report: decode x, y from msg.bytes
                if scout_id not in self.scout_reports:
                    self.scout_reports[scout_id] = []
                self.scout_reports[scout_id].append((msg.bytes // 60, msg.bytes % 60))

    def turn(self):
        """Main king loop: process reports, check timeouts, spawn babies."""
        self._process_reports()
        self._check_dead_babies()
        
        if rc.get_round_num() == 400:
            log(f"Remaining waypoints: {self._all_waypoints}")
            rc.resign()
        
        # Send one queued assignment per turn
        if self.squeak_queue:
            msg = self.squeak_queue.pop(0)
            scout_id = msg // 3601
            waypoint = ((msg % 3601) // 60, msg % 60)
            rc.set_indicator_string(
                f"KING: Assign {scout_id}->{waypoint} | B:{len(self.baby_last_seen)}/{self.MAX_BABIES} S:{len(self.scout_waypoint)}"
            )
            rc.squeak(msg)
            return
        
        # Maintain population of MAX_BABIES
        if len(self.baby_last_seen) < self.MAX_BABIES:
            rc.set_indicator_string(
                f"KING: Spawning | B:{len(self.baby_last_seen)}/{self.MAX_BABIES} S:{len(self.scout_waypoint)}"
            )
            new_id = self._try_spawn_baby()
            if new_id and self.should_scout():
                if self._assign_new_scout(new_id):
                    self._queue_assignment(new_id)