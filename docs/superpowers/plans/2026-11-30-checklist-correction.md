Checklist rejection and customer correction

1. Reuse NEEDS_INFO with requestedUpdateScope CHECKLIST when a manager rejects custom work, preserving the reason and existing quote invalidation.
2. Permit the owning customer to edit the checklist or cancel. Do not allow unrelated supplemental information to bypass correction.
3. Saving a changed checklist creates a revision and returns the order to PENDING. Existing payment/execution locks remain authoritative.
4. Show the correction notice and actions to the customer; block quote progression until the rejected scope is resolved.
5. Test rejection, revision/resubmission, ownership, cancellation, UI actions, and existing notification reuse. No commit or deployment unless requested.
