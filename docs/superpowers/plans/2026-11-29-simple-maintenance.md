Restore direct post-check maintenance

Reference: MaintenanceTicketService and staff MaintenancePage at dev on 2026-11-15.

1. Reuse the existing resolve endpoint and ResolveModal: notes plus device status.
2. Allow qualified Technical staff to resolve unassigned tickets directly; retain ownership checks and lock updates.
3. Finish the ticket workflow when restoring a device; keep ongoing maintenance open. Do not require Manager assignment/acceptance.
4. Preserve other blocking tickets/cycles and record lifecycle completion without inventing an inspection.
5. Restore the simple staff page, normalize staff assignment DTO names, and test API permissions, status updates and UI submission.
6. Run targeted Java/React tests, lint and typecheck. Preserve unrelated local edits and do not commit.
