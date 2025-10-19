package fr.univreunion.bcterm.examples.hotmoka;

/**
 * API-free skeleton of Hotmoka's {@code CrowdFunding} (Fausto Spoto), for BCTerm.
 * The cost-bearing operation is {@code campaigns.get(campaignID)} — a
 * {@code StorageList.get(i)} that walks {@code i} cells of the linked list.
 * Modelled as an explicit index traversal {@code while (k > 0) { c = c.next; k--; }}.
 * {@code BigInteger} → {@code int}; the Takamaka API removed.
 *
 * <p>{@code get} walks to index {@code id} — cost {@code O(id)} (≤ {@code O(len)}).
 */
public class CrowdFunding {

    static class Campaign {
        Campaign next;
        int amount;
        int fundingGoal;
        void receiveToBeneficiary(int a) { }
    }

    private Campaign campaigns;

    /** {@code StorageList.get(id)}: walk {@code id} cells down the campaign list. */
    Campaign get(int id) {
        Campaign c = campaigns;
        int k = id;
        while (k > 0) {          // advance to the id-th campaign
            c = c.next;
            k = k - 1;
        }
        return c;
    }

    /** contribute: locate the campaign by id, then add the amount (straight-line after get). */
    void contribute(int amount, int campaignID) {
        Campaign campaign = get(campaignID);
        campaign.amount = campaign.amount + amount;
    }

    /** checkGoalReached: locate the campaign, compare to its goal (O(id), no extra loop). */
    boolean checkGoalReached(int campaignID) {
        Campaign campaign = get(campaignID);
        if (campaign.amount < campaign.fundingGoal) {
            return false;
        } else {
            int amount = campaign.amount;
            campaign.amount = 0;
            campaign.receiveToBeneficiary(amount);
            return true;
        }
    }
}
