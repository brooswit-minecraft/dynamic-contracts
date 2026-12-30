package io.github.brooswitminecraft.couriercraft.map;

import io.github.brooswitminecraft.couriercraft.contracts.ContractDefinition.Action;
import io.github.brooswitminecraft.couriercraft.contracts.ContractInstance;
import io.github.brooswitminecraft.couriercraft.contracts.Quest;
import io.github.brooswitminecraft.couriercraft.dispatcher.DeliveryContract;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

/**
 * Which places of an accepted contract are marked: the pickup until the parcel is taken, the last place of the job, and
 * the current objective where that is neither. It only reads the saved contract, so it never looks at or makes any land.
 */
public final class ContractMarkPlan {
    private ContractMarkPlan() {}

    public static List<ContractMark> of(ContractInstance contract) {
        // The reward comes by itself, so with nothing else left there is nowhere to go.
        if (contract.complete() || contract.failed() || contract.current().step().action() == Action.REWARD) return List.of();
        return contract.quest() == null ? steps(contract) : quest(contract);
    }

    private static List<ContractMark> steps(ContractInstance contract) {
        var steps = contract.steps();
        int now = contract.cursor(), pickup = -1, last = -1;
        for (int n = now; n < steps.size(); n++) {
            var action = steps.get(n).step().action();
            // The reward is paid wherever the player is.
            if (action == Action.REWARD) continue;
            if (action == Action.TAKE_PARCEL && pickup < 0) pickup = n;
            last = n;
        }
        return last < 0 ? List.of() : marks(contract, pickup, last);
    }

    /**
     * Objectives don't come in the order they are written, and some never come: so only a pickup that is open counts, and
     * the last place is the one the reward itself waits for.
     */
    private static List<ContractMark> quest(ContractInstance contract) {
        var quest = contract.quest();
        int pickup = -1, last = contract.cursor();
        for (int n : quest.open()) if (pickup < 0 && contract.steps().get(n).step().action() == Action.TAKE_PARCEL) pickup = n;
        var reward = quest.nodes().getLast();
        var all = ahead(quest, reward.all());
        var any = ahead(quest, reward.any());
        if (!all.isEmpty()) last = all.getLast();
        else if (!any.isEmpty()) last = any.stream().filter(quest.open()::contains).findFirst().orElse(any.getFirst());
        return marks(contract, pickup, last);
    }

    private static List<Integer> ahead(Quest quest, List<String> names) {
        return IntStream.range(0, quest.nodes().size()).filter(n -> names.contains(quest.nodes().get(n).name()) && !quest.state(n).settled()).boxed().toList();
    }

    private static List<ContractMark> marks(ContractInstance contract, int pickup, int last) {
        int now = contract.cursor();
        List<ContractMark> marks = new ArrayList<>();
        boolean atPickup = pickup >= 0 && samePlace(contract, now, pickup), atLast = !atPickup && samePlace(contract, now, last);
        if (pickup >= 0) marks.add(mark(contract, pickup, ContractMark.Role.PICKUP, atPickup));
        if (pickup < 0 || !samePlace(contract, pickup, last)) marks.add(mark(contract, last, ContractMark.Role.DESTINATION, atLast));
        if (!atPickup && !atLast) marks.add(mark(contract, now, ContractMark.Role.OBJECTIVE, true));
        return marks;
    }

    /** A job from before the contracts had steps knows its destination only. */
    public static List<ContractMark> of(DeliveryContract contract) {
        return List.of(new ContractMark("delivery-" + contract.acceptedAtTick() + "/destination", ContractMark.Role.DESTINATION, true,
                contract.destinationDimension(), (int) contract.destinationStartX(), (int) contract.destinationStartY(),
                (int) contract.destinationStartZ(), false, "Delivery destination"));
    }

    private static ContractMark mark(ContractInstance contract, int step, ContractMark.Role role, boolean current) {
        var place = contract.steps().get(current ? contract.cursor() : step);
        var target = place.target();
        String what = current ? place.step().description() : role == ContractMark.Role.PICKUP ? "pickup" : "destination";
        return new ContractMark(contract.id() + "/" + role.name().toLowerCase(Locale.ROOT), role, current, target.dimension(),
                target.x(), target.y(), target.z(), target.participant() != null, contract.title() + ": " + what);
    }

    /** The height counts only between two that were really found: one villager may live above another. */
    private static boolean samePlace(ContractInstance contract, int a, int b) {
        var one = contract.steps().get(a).target();
        var other = contract.steps().get(b).target();
        boolean found = one.participant() != null && other.participant() != null;
        return one.x() == other.x() && one.z() == other.z() && one.dimension().equals(other.dimension()) && (!found || one.y() == other.y());
    }
}
