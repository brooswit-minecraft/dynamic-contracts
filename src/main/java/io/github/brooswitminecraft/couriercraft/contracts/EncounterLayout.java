package io.github.brooswitminecraft.couriercraft.contracts;

/** Where the members of a marked group want to stand around their site, and how much land that can touch. */
final class EncounterLayout {
    /** The largest group a definition or a rank can ask for. */
    static final int MAX_GROUP=16;
    /** Columns searched around each wanted spot. */
    static final int SEARCH=16;
    private static final int PER_ROW=4,APART=3;
    /** Room for a wide body that stands on the outermost column. */
    private static final int BODY=2;
    /** Blocks around the site that must be loaded, so that no member of the largest group is ever judged on missing land. */
    static final int REACH;
    static{
        int far=0;
        for(int n=0;n<MAX_GROUP;n++)far=Math.max(far,Math.max(Math.abs(dx(n)),Math.abs(dz(n))));
        REACH=far+SEARCH+BODY;
    }
    private EncounterLayout(){}
    static int dx(int n){return (n%PER_ROW-2)*APART;}
    static int dz(int n){return (n/PER_ROW-2)*APART;}
}
