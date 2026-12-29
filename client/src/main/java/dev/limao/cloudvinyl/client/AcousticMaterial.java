package dev.limao.cloudvinyl.client;

/** Geometry and medium labels. In the world the exact SoundType selects
 * the response, even when two different blocks share a geometry label. */
enum AcousticMaterial {
    UNTAGGED("DEFAULT"), STONE("STONE"), POLISHED("POLISHED_DEEPSLATE"),
    BRICK("TUFF_BRICKS"), TIMBER("WOOD"), BOOKS("CHISELED_BOOKSHELF"),
    FABRIC("WOOL"), CARPET("WOOL"), GLASS("GLASS"), METAL("METAL"),
    CRYSTAL("AMETHYST"), EARTH("GRAVEL"), SAND("SAND"), SNOW("SNOW"),
    ICE("GLASS"), GEL("HONEY_BLOCK"), CERAMIC("DECORATED_POT"),
    GRILLE("COPPER_GRATE"), LEAF("AZALEA_LEAVES"),
    WATER(AcousticResponse.WATER), LAVA(AcousticResponse.LAVA);

    static final int WET=1<<30;
    private static final AcousticMaterial[] TABLE=values();
    final int code;
    AcousticMaterial(String type) {this(AcousticResponse.index(type));}
    AcousticMaterial(int index) {code=ordinal()<<24|index;}
    int withResponse(int index) {return ordinal()<<24|index;}
    static AcousticMaterial of(int surface) {return TABLE[(surface>>>24)&63];}
    boolean liquid() {return this==WATER || this==LAVA;}
    static boolean permeable(int surface) {
        if (surface<=0) return surface==0;
        AcousticMaterial m=of(surface);
        return m.liquid() || m==GRILLE;
    }
}
