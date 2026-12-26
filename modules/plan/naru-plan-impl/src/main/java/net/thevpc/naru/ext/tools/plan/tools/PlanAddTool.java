package net.thevpc.naru.ext.tools.plan.tools;

import net.thevpc.naru.api.model.NaruToolDefinition;
import net.thevpc.naru.api.model.NaruToolDefinitionFunction;
import net.thevpc.naru.api.registry.DefaultNaruTool;
import net.thevpc.naru.api.registry.NaruToolCallContext;
import net.thevpc.naru.api.registry.NaruToolParameter;
import net.thevpc.naru.api.task.NaruTask;
import net.thevpc.naru.ext.tools.plan.NaruPlan;
import net.thevpc.naru.ext.tools.plan.NaruPlanExtension;
import net.thevpc.naru.ext.tools.plan.NaruPlanItemSpec;
import net.thevpc.naru.ext.tools.plan.NaruPlanValidatorKind;
import net.thevpc.naru.ext.tools.plan.tags.NaruPlanToolTagProvider;
import net.thevpc.nuts.elem.NElement;
import net.thevpc.nuts.text.NMsg;
import net.thevpc.nuts.text.NText;
import net.thevpc.nuts.util.NOptional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Incrementally extends an existing plan with new items. Dependencies may name
 * keys already declared in the plan as well as keys from this batch.
 */
public class PlanAddTool extends DefaultNaruTool {

    public PlanAddTool() {
        super("plan_add", new String[]{NaruPlanToolTagProvider.PLAN_TAG});
    }

    @Override
    public NText getDescription(NaruTask task) {
        return NText.ofPlain("Append one or more items to an existing plan. Dependencies may refer to keys "
                + "already declared in the plan or to keys introduced in this call. "
                + "The plan is not activated by this tool.");
    }

    @Override
    public NaruToolDefinition getDefinition(NaruTask task) {
        NaruToolParameter itemSchema = NaruToolParameter.object("item", "A single plan item", true,
                NaruToolParameter.string("description", "What this item must accomplish", true).build(),
                NaruToolParameter.string("key", "Short local name other items can reference in dependsOn", false).build(),
                NaruToolParameter.array("dependsOn",
                        "Keys of the items that must finish before this one can start", false,
                        NaruToolParameter.string("depends_on", "Key of a preceding item", true).build()).build(),
                NaruToolParameter.string("validator",
                        "Gate that must pass before this item counts as done", false)
                        .enumValues(Arrays.asList("none", "model_review", "user_approval")).build()
        ).build();
        return new NaruToolDefinitionFunction(
                name(), getDescription(task),
                NaruToolParameter.string("plan_id", "Plan id/prefix; defaults to the active plan", false).build(),
                NaruToolParameter.array("items", "Items to append to the plan", true, itemSchema).build()
        );
    }

    @Override
    public String execute(NaruToolCallContext context) {
        NaruTask task = context.task();
        String planRef = context.stringArg("plan_id").onBlankEmpty().orNull();
        NOptional<NaruPlan> planOpt = planRef == null
                ? NaruPlanExtension.plans(task.session()).activePlan()
                : NaruPlanExtension.plans(task.session()).findPlan(planRef);
        if (planOpt.isError()) {
            return "ERROR: " + optionalMessage(planOpt, "could not resolve plan");
        }
        NaruPlan plan = planOpt.orNull();
        if (plan == null) {
            return "ERROR: no active plan; create one with plan_create or pass plan_id";
        }
        NElement arr = context.arg("items").map(NElement::of).orNull();
        if (arr == null || !arr.isAnyArray()) {
            return "ERROR: items is required and must be an array";
        }
        List<NaruPlanItemSpec> specs = new ArrayList<>();
        int index = 0;
        for (NElement el : arr.asArray().get()) {
            PlanCreateTool.NObjectLike o = PlanCreateTool.NObjectLike.of(el);
            if (o == null) {
                return "ERROR: items at index " + index + " is not valid";
            }
            String description = o.string("description");
            if (description == null) {
                return "ERROR: items at index " + index + " is missing description parameter";
            }
            NaruPlanItemSpec spec = NaruPlanItemSpec.of(description);
            String key = o.string("key");
            if (key != null) {
                spec.key(key);
            }
            List<String> deps = o.stringList("dependsOn");
            if (!deps.isEmpty()) {
                spec.dependsOn(deps);
            }
            String validator = o.string("validator");
            if (validator != null) {
                NOptional<NaruPlanValidatorKind> parsed = NaruPlanValidatorKind.parse(validator);
                if (parsed.isError() || !parsed.isPresent()) {
                    return "ERROR: invalid validator '" + validator
                            + "' (use none, model_review or user_approval)";
                }
                spec.validator(parsed.get());
            }
            specs.add(spec);
            index++;
        }
        if (specs.isEmpty()) {
            return "ERROR: at least one item with a description is required";
        }
        NOptional<NaruPlan> added = NaruPlanExtension.plans(task.session()).addItems(plan.id(), specs);
        if (added.isError() || !added.isPresent()) {
            return "ERROR: " + optionalMessage(added, "the plan rejected those items");
        }
        return "Items added to plan " + plan.id() + ":\n" + added.orNull().render().filteredText();
    }

    private static String optionalMessage(NOptional<?> result, String fallback) {
        java.util.function.Supplier<NMsg> supplier = result.message();
        NMsg msg = supplier == null ? null : supplier.get();
        String s = msg == null ? null : msg.toString();
        return s == null || s.isBlank() ? fallback : s;
    }
}
