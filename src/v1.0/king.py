from battlecode26 import *

class King:
    """Manages waypoint assignment, scout tracking, and mine collection."""
    _SPAWN_OFFSETS = [(-2, 0), (-1, -1), (-1, 0), (-1, 1), (0, -2), (0, -1), (0, 1), (0, 2), (1, -1), (1, 0), (1, 1), (2, 0)]
    BABY_DEATH_TIMEOUT = 50
    MAX_BABIES = 5

    def __init__(self, *, step=7, max_offset=30):
        home = rc.get_location()
        self._all_waypoints = self._compute_waypoints(home.x, home.y, step, max_offset)
        
        # Waypoint tracking
        self.scouted = set()
        self.scouting = set()
        
        # Scout management
        self.scout_waypoint = {}
        self.scout_last_seen = {}
        self.scout_reports = {}
        self.scout_last_report_processed = {}  # scout_id -> round when we last processed their -1
        
        # All baby tracking (scouts + workers)
        self.all_babies = {}  # baby_id -> last_seen_round
        
        # Mine storage (shared array: [0..7]=coords, [8]=count)
        self.known_mines = set()
        
        # One squeak per turn
        self.squeak_queue = []

    def _compute_waypoints(self, start_x, start_y, step, max_offset):
        """Generate spiral waypoints around start position."""
        coords, x, y, dx, dy = [], 0, 0, 0, -step
        w, h = rc.get_map_width(), rc.get_map_height()
        for _ in range(((max_offset // step) * 2 + 1) ** 2):
            gx, gy = start_x + x, start_y + y
            # Skip king's location (0, 0 offset)
            if (x != 0 or y != 0) and 0 <= gx < w and 0 <= gy < h and abs(x) <= max_offset and abs(y) <= max_offset:
                coords.append((gx, gy))
            if x == y or (x < 0 and x == -y) or (x > 0 and x == step - y):
                dx, dy = -dy, dx
            x, y = x + dx, y + dy
            if abs(x) > max_offset + step and abs(y) > max_offset + step:
                break
        return coords

    def get_waypoint(self):
        """Return first waypoint not in `scouted` or `scouting`, else False."""
        for p in self._all_waypoints:
            if p not in self.scouted and p not in self.scouting:
                return p
        return False

    def should_scout(self):
        unscouted = len(self._all_waypoints) - len(self.scouted) - len(self.scouting)
        living = len(self.scout_last_seen)
        return living < unscouted and living < 20

    def _try_spawn_baby(self):
        """Spawn a BABY_RAT and return (new_id, spawn_loc) or (None, None)."""
        here = rc.get_location()
        for dx, dy in self._SPAWN_OFFSETS:
            loc = here.translate(dx, dy)
            if rc.can_build_rat(loc):
                rc.build_rat(loc)
                if rc.can_sense_robot_at_location(loc):
                    info = rc.sense_robot_at_location(loc)
                    # Track new baby
                    self.all_babies[info.id] = rc.get_round_num()
                    return info.id, loc
        return None, None

    def _assign_new_scout(self, scout_id):
        wp = self.get_waypoint()
        if not wp:
            return False
        self.scouting.add(wp)
        self.scout_waypoint[scout_id] = wp
        self.scout_last_seen[scout_id] = rc.get_round_num()
        return True

    def _queue_assignment(self, scout_id):
        if scout_id in self.scout_waypoint:
            wp = self.scout_waypoint[scout_id]
            self.squeak_queue.append(scout_id * 3601 + wp[0] * 60 + wp[1])

    def _check_dead_babies(self):
        """Remove babies that haven't been seen in BABY_DEATH_TIMEOUT rounds."""
        now = rc.get_round_num()
        for baby_id, last_seen in list(self.all_babies.items()):
            if now - last_seen >= self.BABY_DEATH_TIMEOUT:
                # Remove from all tracking
                if baby_id in self.scout_waypoint:
                    self.scouting.discard(self.scout_waypoint[baby_id])
                    del self.scout_waypoint[baby_id]
                if baby_id in self.scout_last_seen:
                    del self.scout_last_seen[baby_id]
                if baby_id in self.scout_reports:
                    del self.scout_reports[baby_id]
                del self.all_babies[baby_id]

    def _process_reports(self):
        """Read scout reports, store mines, and queue reassignments."""
        processed_scouts = set()  # Track which scouts finished reporting this turn
        now = rc.get_round_num()
        for msg in rc.read_squeaks(-1):
            scout_id = msg.sender_id
            # Update tracking for any baby that squeaks
            if scout_id in self.all_babies:
                self.all_babies[scout_id] = now
            if scout_id in self.scout_waypoint:
                self.scout_last_seen[scout_id] = now
            if msg.bytes == -1:
                # Report finished - only process if scout is on active mission
                if scout_id not in self.scout_waypoint:
                    continue  # Old squeak from previous mission or not our scout
                if scout_id in processed_scouts:
                    continue  # Already processed this scout this turn
                # Skip if we already processed a report finish recently (prevent processing old -1s from history)
                if scout_id in self.scout_last_report_processed:
                    if now - self.scout_last_report_processed[scout_id] < 10:  # Within squeak history window
                        continue
                processed_scouts.add(scout_id)
                self.scout_last_report_processed[scout_id] = now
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
                if scout_id in self.scout_waypoint:
                    self.scouted.add(self.scout_waypoint[scout_id])
                    self.scouting.discard(self.scout_waypoint[scout_id])
                    del self.scout_waypoint[scout_id]
                if scout_id in self.scout_last_seen:
                    del self.scout_last_seen[scout_id]
                    # Reassign if needed (otherwise scout will timeout to worker)
                    if self.should_scout() and self._assign_new_scout(scout_id):
                        self._queue_assignment(scout_id)
            elif msg.bytes >= 0:
                # Mine report
                if scout_id not in self.scout_reports:
                    self.scout_reports[scout_id] = []
                self.scout_reports[scout_id].append((msg.bytes // 60, msg.bytes % 60))

    def turn(self):
        """Main king loop: process reports, check timeouts, spawn babies."""
        self._process_reports()
        self._check_dead_babies()
        
        babies = len(self.all_babies)
        scouts = len(self.scout_waypoint)
        mines = len(self.known_mines)
        
        # One squeak per turn from queue
        if self.squeak_queue:
            msg = self.squeak_queue.pop(0)
            scout_id = msg // 3601
            offset = msg % 3601
            waypoint = (offset // 60, offset % 60)
            rc.set_indicator_string(f"KING: Assigning {scout_id}->{waypoint} {msg}| B:{babies} S:{scouts}")
            rc.squeak(msg)
            return
        # Maintain population of MAX_BABIES
        if len(self.all_babies) < self.MAX_BABIES:
            rc.set_indicator_string(f"KING: Spawning baby | B:{babies}/{self.MAX_BABIES} S:{scouts}")
            new_id, _ = self._try_spawn_baby()
            if new_id:
                # Spawn as scout if we need scouting, otherwise worker
                if self.should_scout() and self._assign_new_scout(new_id):
                    self._queue_assignment(new_id)
                # If not scout, baby will timeout to worker automatically
        else:
            rc.set_indicator_string(f"KING: Idle | B:{babies}/{self.MAX_BABIES} S:{scouts}")


