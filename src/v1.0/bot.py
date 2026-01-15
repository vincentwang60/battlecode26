
from battlecode26 import *
from king import King
from baby import baby_turn

# Minimal starter bot:
# - RAT_KING: controlled by King class (king.py)
# - BABY_RAT: dispatches to scout/worker mode (baby.py)

turn_count = 0

_king = None


def turn() -> None:
    global turn_count, _king
    turn_count += 1
    try:
        t = rc.get_type()
        if t == UnitType.RAT_KING:
            if _king is None:
                _king = King()
            _king.turn()
        elif t == UnitType.BABY_RAT:
            baby_turn()
    except GameActionException as e:
        log("GameActionException: " + str(e))
    except Exception as e:
        log("Exception: " + str(e))
