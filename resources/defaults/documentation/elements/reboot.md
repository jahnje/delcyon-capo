The machine, not the client:

- `action="check"` - whether it needs a reboot (`needs-restarting -r`, or `/var/run/reboot-required` on Debian). Read-only, always allowed. Answers `needed` (true, false or unknown) and `reason`.
- `action="now"` - reboots it, a few seconds after answering. Needs the policy's `reboot` permission (on when the policy leaves it out).
