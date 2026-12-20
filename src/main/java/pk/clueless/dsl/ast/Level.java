package pk.clueless.dsl.ast;

/**
 * A level of the place hierarchy that a rule can talk about.
 * Routes (like the M-2) sit outside the tree and are only used to restrict.
 */
public enum Level {
    PROVINCE,
    CITY,
    AREA,
    ROUTE
}
