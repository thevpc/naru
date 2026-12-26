package net.thevpc.naru.ext.budget;

import net.thevpc.naru.api.agent.NaruSession;
import net.thevpc.naru.api.model.NaruModelKey;
import net.thevpc.naru.api.model.NaruProviderRateLimitInfo;
import net.thevpc.naru.ext.budget.store.NaruBudgetStoreQuery;

import net.thevpc.naru.api.task.NaruTask;

import java.util.List;
import java.util.Map;

/**
 * Running totals of token spend, per model and per user.
 * <p>
 * Owned by {@link NaruBudgetExtension}, so one instance serves exactly one session and does
 * not need the session passed to every call. Obtain it with
 * {@link NaruBudgetExtension#budget(NaruSession)}.
 */
public interface NaruBudgetService {
    /**
     * Folds one completed model call into the running totals for the model, both for the
     * call's own user and for the model overall.
     */
    void trackTransaction(NaruTokenTransaction transaction);

    /**
     * The price stored for these labels' {@code provider}/{@code model}, or null
     * when the model is unpriced.
     */
    NaruUnitPrice priceFor(Labels labels);

    /**
     * The session's price table. Prices are configured here and snapshotted into
     * each transaction as it is tracked.
     */
    NaruBudgetPriceTable priceTable();

    /**
     * Totals for one model, or null-safe zeroes when nothing has been recorded.
     *
     * @param user may be null, meaning "all users"
     */
    NaruModelBudgetStats findModelBudgetStats(NaruModelKey model, String user, Labels labels);

    NaruModelBudgetStats findModelBudgetStats(NaruBudgetStoreQuery query);

    /**
     * Totals for every model with at least one recorded call. One row per model, with users
     * already folded in.
     */
    List<NaruModelBudgetStats> findByModelBudgetStats(NaruBudgetStoreQuery query);

    /**
     * The raw transactions matching a query. The report groups these in memory by an
     * arbitrary tuple of label keys, which an aggregate cannot express; the aggregate
     * helpers stay for the callers that only want one row.
     */
    List<NaruTokenTransaction> findTransactions(NaruBudgetStoreQuery query);

    /**
     * Records a provider's self-reported rate limits, replacing any previous report from
     * that provider for this session.
     */
    void trackProviderStats(NaruProviderRateLimitInfo stats);

    /**
     * The most recent rate-limit report per provider for this session.
     */
    List<NaruProviderRateLimitInfo> findProviderRateLimitInfos();

    /** All configured caps for this project. */
    Map<String, NaruBudgetCap> caps();

    void setCap(NaruBudgetCap cap);

    NaruBudgetCap unsetCap(String id);

    /** Usage/limit status for every cap that applies to the given task's call labels. */
    List<NaruBudgetCapStatus> capStatuses(NaruTask task);
}
