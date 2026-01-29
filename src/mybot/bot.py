
from battlecode26 import *
from king import King
from baby import Baby

turn_count = 0

_unit = None


def turn() -> None:
    global turn_count, _unit
    turn_count += 1
    t = rc.get_type()
    if _unit is None:
        _unit = King() if t == UnitType.RAT_KING else Baby()
    _unit.turn()