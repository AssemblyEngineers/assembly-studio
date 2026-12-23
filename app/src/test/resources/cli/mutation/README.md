The apply and sandbox rollback stdout streams are copied unchanged from Assembly Engine commit
a62c79b1d2c5e3c8c0aabbd34cc3180d5832badc under
`engine/conformance/fixtures/{apply,rollback}/<fixture>/stdout.txt`.
They are recorded contract examples, not evidence of a live execution or artifact integrity.

The two live rollback streams are recorded JSON examples from Assembly Engine revision
`e2dce46f84ab096e4896ae4476368b797d7ec362`. They cover a partial individual rollback and a staged
rollback whose final stage sends no request and reports two cells left.

The `*-not-put-back-*` streams are the `stdout.txt` of the fixtures of the same name, copied
unchanged from Assembly Engine commit `6fe8b58a` under
`engine/conformance/fixtures/{apply,rollback}/`. They are recorded contract examples of a refusal
that names the cells a failed change could not put back (`AE6019`).
