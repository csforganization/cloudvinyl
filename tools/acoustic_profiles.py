"""Expected UI and JSON contracts for the collector's local settings."""

# Only the shipped 1.0.5 client uses the archived, single-section evidence.
FROZEN_105 = 'c2727875b0dcd93a394a6a61e228c34ae27710808b89dbd1a968bdf309a58c24'

SECTIONS = {
    'BASIC': ('rays', 'bounces', 'range', 'adaptation', 'occlusion', 'diffraction', 'reflections', 'decay'),
    'EDGES': ('bends', 'horizontalSearch', 'verticalSearch', 'rimAttempts', 'openingRange', 'openingHeight',
              'shaftRange', 'openingChecks'),
    'RETURNS': ('pathLength', 'extraDistance', 'connections', 'blockedConnections', 'minEnergy', 'scatter',
                'airAbsorption', 'earlyPaths'),
    'REVERB': ('wallHigh', 'edgeTone', 'earlyGain', 'earlyTone', 'tailGain', 'tailTone', 'preDelay', 'lateStart'),
}
# Rays, reflections, segment, bends, total distance, regular/obstructed connections.
PROFILES = {
    'ECO': [12, 1, 24, 2, 48, 1, 3],
    'LOW': [18, 2, 36, 3, 70, 2, 5],
    'MEDIUM': [24, 3, 50, 4, 94, 3, 8],
    'HIGH': [36, 5, 56, 6, 110, 5, 12],
    'ULTRA': [48, 8, 64, 8, 128, 8, 16],
}


def expected(preset, **edits):
    rays, reflections, segment, bends, total, connections, blocked = PROFILES[preset]
    values = [rays, reflections, segment, 65, 100, 100, 100, 100,
              bends, 32, 6, bends, 6, 2, 3, bends,
              total, 71, connections, blocked, 9, 100, 100, 4,
              100, 100, 100, 100, 100, 100, 100, 42]
    names = [key for group in SECTIONS.values() for key in group]
    assert edits.keys() <= set(names)
    return dict(zip(names, values, strict=True)) | edits
