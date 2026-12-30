package io.github.brooswitminecraft.couriercraft.map;

import java.util.Objects;

/**
 * One place of the player's own accepted contract, as shown on a map mod.
 *
 * @param id          the same for this place of this contract as long as it is shown, and never shared with another contract
 * @param current     whether the contract sends the player there now
 * @param exactHeight whether somebody was really found at {@code y}; the height of a planned site is only a guess
 */
public record ContractMark(String id, Role role, boolean current, String dimension, int x, int y, int z, boolean exactHeight, String name) {
    public static final int MAX_NAME = 120;

    public enum Role { PICKUP, DESTINATION, OBJECTIVE }

    public ContractMark {
        Objects.requireNonNull(id);
        Objects.requireNonNull(role);
        Objects.requireNonNull(dimension);
        if (name.length() > MAX_NAME) name = name.substring(0, MAX_NAME);
    }
}
