from battlecode26 import *
import random

class Baby:
    WORKER_TIMEOUT = 5  # Rounds to wait for assignment before becoming worker
    
    def __init__(self):
        self.spawn_loc = None
        self.target = None
        self.returning = False
        self.wall_follow_direction = random.choice(['left', 'right'])
        self.coord_visits = []
        self.idle_count = 0
        # Scout state
        self.sensing_at_waypoint = False
        self.sensing_directions = []
        self.assignment_round = 0
        self.found_mines = set()
        self.reporting = False
        # Worker state
        self.current_mine_index = 0
    
    def turn(self):
        # Wait for class assignment
        if self._listen_for_messages():
            self.__class__ = Scout
            rc.set_indicator_string(f"Spawn Scout->{self.target}")
            self.turn()
            return
        self.idle_count += 1
        if self.idle_count >= self.WORKER_TIMEOUT:
            rc.set_indicator_string("Spawn Timeout->Worker")
            self.__class__ = Worker
            self.turn()

    def _get_repeat_visits(self):
        """Get set of coordinates visited more than once in last 5 rounds."""
        cutoff = rc.get_round_num() - 10
        self.coord_visits = [(r, coord) for r, coord in self.coord_visits if r > cutoff]
        # Count visits per coordinate
        coord_counts = {}
        for _, coord in self.coord_visits:
            coord_counts[coord] = coord_counts.get(coord, 0) + 1
        return {coord for coord, count in coord_counts.items() if count > 1}

    def navigate(self, target, tolerance):
        if not rc.is_movement_ready():
            return False
        
        my_loc = rc.get_location()
        self.coord_visits.append((rc.get_round_num(), (my_loc.x, my_loc.y)))
        if distance_squared_to(my_loc, target) <= tolerance ** 2:
            return True

        target_dir = direction_to(my_loc, target)
        forward_coord = (my_loc.add(target_dir).x, my_loc.add(target_dir).y)
        
        # Try to move in the target direction
        if rc.can_move(target_dir) and forward_coord not in self._get_repeat_visits():
            if rc.get_direction() != target_dir and rc.is_turning_ready():
                rc.turn(target_dir)
            rc.move(target_dir)
            return False

        # Follow wall: into, along, away, backwards
        current = rc.get_direction()
        for _ in range(5):
            next_coord = (my_loc.add(current).x, my_loc.add(current).y)
            if rc.can_move(current) and next_coord not in self._get_repeat_visits():
                if rc.is_turning_ready():
                    rc.turn(current)
                rc.move(current)
                return False   
            current = current.rotate_left() if self.wall_follow_direction == 'left' else current.rotate_right()
        return False

    def _listen_for_messages(self):
        for msg in rc.read_squeaks(rc.get_round_num()):
            if msg.bytes // 3601 == rc.get_id():
                payload = msg.bytes % 3601
                x, y = payload // 60, payload % 60
                self.target = (x, y)
                self.returning = False
                self.coord_visits = []
                self.assignment_round = rc.get_round_num()
                self.found_mines = set()
                self.reporting = False
                self.spawn_loc = MapLocation(msg.source_loc['x'], msg.source_loc['y'])
                return True
        return False
        
    def _get_mines_from_shared_array(self):
        """Read mine locations from shared array."""
        mine_count = rc.read_shared_array(8)
        return [(rc.read_shared_array(i * 2), rc.read_shared_array(i * 2 + 1)) 
                for i in range(mine_count)]

class Worker(Baby):
    def turn(self):
        if not self.spawn_loc:
            self._look_for_king()
            return
        # Return cheese to king
        if rc.get_raw_cheese() > 0:
            rc.set_indicator_string(f"Worker: Returning cheese to king {self.spawn_loc}")
            self.navigate(self.spawn_loc, 3)
            if rc.can_transfer_cheese(self.spawn_loc, rc.get_raw_cheese()):
                rc.transfer_cheese(self.spawn_loc, rc.get_raw_cheese())
            return
        if not self.target:
            self._sense_cheese()
        # Navigate to seen cheese at self.target
        if self.target:
            rc.set_indicator_string(f"Worker: ->cheese @{self.target}")
            self.navigate(self.target, 1)
            if rc.can_pick_up_cheese(self.target):
                rc.pick_up_cheese(self.target)
                self.target = None
                self.coord_visits = []
                return
            # Check if cheese is gone
            if rc.can_sense_location(self.target):
                if rc.sense_map_info(self.target).cheese_amount == 0:
                    self.target = None
                    self.coord_visits = []
                    return
    
        # No cheese visible, navigate to mines
        mines = self._get_mines_from_shared_array()
        if not mines:
            rc.set_indicator_string("Worker: No mines known")
            return
        mine = mines[self.current_mine_index % len(mines)]
        mine_location = MapLocation(mine[0], mine[1])
        rc.set_indicator_string(f"Worker: ->mine{self.current_mine_index} {mine}")
        if self.navigate(mine_location, 1):
            self.current_mine_index = (self.current_mine_index + 1) % len(mines)
            self.coord_visits = []

    def _look_for_king(self):
        for info in rc.sense_nearby_robots():
            if info.type == UnitType.RAT_KING:
                self.spawn_loc = info.location
                return
        rc.set_indicator_string("Worker: Looking for king")
        if rc.can_turn(rc.get_direction().rotate_left()):
            rc.turn(rc.get_direction().rotate_left())
            
    def _sense_cheese(self):
        """Sense for cheese in vision range. Returns closest cheese location or None."""
        closest_cheese = None
        closest_dist = float('inf')
        my_loc = rc.get_location()
        
        for info in rc.sense_nearby_map_infos():
            if info.cheese_amount > 0 and info.is_passable:
                dist = distance_squared_to(my_loc, info.location)
                if dist < closest_dist:
                    closest_dist = dist
                    closest_cheese = info.location
        self.target = closest_cheese

class Scout(Baby):
    def turn(self):
        # Timeout: No reassignment after report
        if self.idle_count >= self.WORKER_TIMEOUT:
            rc.set_indicator_string("No Reassign->Worker")
            self.__class__ = Worker
            return
        if self.target is None:
            rc.set_indicator_string("SCOUT: Waiting for assignment")
            self.idle_count += 1
            if self._listen_for_messages():
                self.idle_count = 0

        # Remember any unknown mines
        known = set(self._get_mines_from_shared_array())
        for info in rc.sense_nearby_map_infos():
            mine = (info.location.x, info.location.y)
            if info.has_cheese_mine and mine not in self.found_mines and mine not in known:
                self.found_mines.add(mine)
                
        if self.target is not None:
            # Navigate to spawn location or target waypoint
            target = self.spawn_loc if self.returning else MapLocation(self.target[0], self.target[1])
            rc.set_indicator_string(f"Returning->{target}" if self.returning else f"Scouting->{target}")
            if not self.returning and rc.get_round_num() - self.assignment_round >= 40:
                self.returning = True
                self.coord_visits = []
                return
            tolerance = 4 if self.returning else 2
            if self.navigate(target, tolerance):
                if self.returning:
                    self.reporting = True
                elif not self.sensing_at_waypoint:
                    self.sensing_at_waypoint, self.sensing_directions = True, [Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST]
            # If reached home, report. If reached target, sense
            if self.reporting:
                rc.set_indicator_string(f"SCOUT: Reporting ({len(self.found_mines)} mines) {self.target}")
                self._report_home()
                return
            if self.sensing_at_waypoint:
                rc.set_indicator_string(f"SCOUT: Sensing @ waypoint {self.target}")
                self._sense_nesw()
                self.coord_visits = []
                return

    def _report_home(self):
        if self.found_mines:
            mine = self.found_mines.pop()
            rc.squeak(mine[0] * 60 + mine[1])
        else:
            rc.squeak(-(self.target[0] * 60 + self.target[1]))
            self.target = None
            self.returning = False
            self.reporting = False

    def _sense_nesw(self):
        if rc.get_turning_cooldown_turns() > 0:
            return
        if self.sensing_directions:
            next_dir = self.sensing_directions.pop(0)
            if rc.get_direction() != next_dir:
                if rc.is_turning_ready() and rc.can_turn(next_dir):
                    rc.turn(next_dir)
        else:
            self.sensing_at_waypoint, self.returning = False, True