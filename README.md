# declare-consistency

Checks whether a timed DECLARE specification is **temporally consistent** given a resource assignment
with per-resource durations, i.e. whether at least one timed trace exists, together with a choice of
resource for every execution, that satisfies all constraints.

```
mvn package
java -jar target/declare-consistency.jar \
  --declare input/declare/a20g6_7_timed_parsed.decl \
  --assignment input/assignments/a20g6_resource_3.json

# the model alone, and the model together with a Petri net
java -jar target/declare-consistency.jar \
  --declare input/declare/a20g6_7_timed_parsed.decl \
  --assignment input/assignments/a20g6_resource_3.json \
  --petri-net input/petrinet/a20g6.pnml

# structural (untimed) consistency only, no assignment needed
java -jar target/declare-consistency.jar --declare model.decl --structural
```

| option | meaning |
|---|---|
| `-d, --declare <file>` | DECLARE model (`.decl`); a leading `@` is accepted |
| `-a, --assignment <file>` | resource assignment (`.json`); not needed with `--structural` |
| `-p, --petri-net <file>` | Petri net (`.pnml`): also check the model [together with the net](#petri-net) |
| `-s, --structural` | only check [structural consistency](#structural-consistency) |
| `--max-nodes <n>` | BDD nodes a structural search may use before it gives up (default 4000000) |
| `-b, --backend <z3\|mightyppl\|both>` | checker back-end (default `z3`) |
| `-k, --max-length <n>` | longest trace the bounded Z3 checker tries (default 15; with a net, a [gap](#petri-net) counts as one event) |
| `--timeout <ms>` | Z3 timeout per trace length |
| `--mightyppl-cmd <cmd>` | how to run MightyPPL (default `$MIGHTYPPL_CMD`, else `mitppl`), see below |
| `--mightyppl-timeout <s>` | MightyPPL timeout |
| `--emit-mightyppl <file>` | keep the formula file given to MightyPPL (with a net, the formula with the net goes to `<name>-net.<ext>`) |
| `--ignore-activation-windows` | drop the absolute activation windows (and unary windows) |
| `--non-empty` | do not accept the empty trace as a witness |
| `--emit-mitl <file>` | write the MITL specification to a file |
| `-q, --quiet` | print only warnings and the result |

Exit code: `0` consistent, `1` inconsistent / no trace found within the bound / unknown, `2` input
error, `3` the two back-ends contradict each other. With `--structural`: `0` structurally
consistent, `1` structurally inconsistent / unknown. With `--petri-net` there are two results,
`Result (DECLARE model)` and `Result (with the Petri net)`; the exit code is `0` if both are
consistent, `1` if the model alone is not, `4` if only the combination with the net is not, and `3`
if the back-ends contradict each other on either.

## Pipeline

1. **Parse** (`consistency.declare`): `.decl` files, ported from the provided `java/` code.
   The two time-condition formats are supported:
   - `Response[A, B] | | | 2,5,h`: target window only (the main format)
   - `Response[A, B] | | | A,0,100,h/B,2,5,h`: activation window / target window

   The activity names inside the window suffix are ignored, and windows are assigned by position.
   This also fixes the crash of the original `assignTimeConditions` on the short format.
   Data conditions are parsed with the grammar of the original `FormulaParser`
   (`consistency.data`), see [Data conditions](#data-conditions).
2. **Assignment** (`consistency.assignment`): JSON `[{task, resource, duration}]`. The validator
   reports constrained activities without a duration as an error. An activity that no constraint
   mentions and that has no duration is a warning, and it is left out. Unknown tasks are only
   reported. With a Petri net, every activity of the net needs a duration (an error otherwise).
   - **Petri net** (`consistency.petrinet`, optional): the PNML file is parsed, its reachability
     graph is built and turned into an automaton over the constrained activities, see
     [Petri net](#petri-net).
3. **Group by activation** (`consistency.grouping`): every binary constraint becomes one or more
   `TimedRule`s (activation, activation condition, kind, target, target condition, windows).
   Rules with the same activation activity and an equivalent activation condition form one
   `ActivationGroup`. Succession-style templates give one rule per direction.
   `ActivationAnalysis` then reports which groups one event can activate together, and the chains
   between groups.
4. **Structural check** (`consistency.structure`): is there any trace at all once windows,
   durations and resources are dropped? A conflict found here can prove the timed model
   inconsistent; the back-ends are then skipped. See [Structural consistency](#structural-consistency).
5. **Translate to MITL** (`consistency.translation`) into a checker-independent `Specification`
   (`consistency.mitl`): an alphabet, formulas required initially, and formulas required always.
   Each activation group becomes one invariant per activation-duration class.
6. **Check** (`consistency.check`): `ConsistencyChecker` back-ends, `Z3BoundedChecker` and
   `MightyPplChecker`.

With a Petri net, steps 4–6 run twice: once for the model alone and once for the model together
with the net.

## Semantics

- **Time:** dense, in hours. Time 0 is the first event of the trace.
- **Execution is sequential:** one activity at a time. An execution of activity `X` on resource
  `r` takes `duration(X, r)` hours. Every execution picks its resource independently.
- **Target window `[l, u]`:** bounds the gap between the *end* of the earlier execution and the
  *start* of the later one.
  - Response family: from the end of the activation to the start of the target.
  - Precedence family (activation and target swapped, past operators): the activation (second
    argument) can only start if the target (first argument) finished within the past `[l, u]`.
- **Activation window:** absolute. The rule only applies to activations that *start* within it.
  Unary windows are absolute too: `Existence[B] | | 0,100,h` means B starts in `[0,100]`.
- **No window:** the rule is untimed.
- **Activities that no constraint mentions:** they may occur anywhere in a trace, if the assignment
  gives them a duration. Between A and B such an activity satisfies `Not Chain Response[A, B]`, and
  as the first event it starts the clock for absolute windows.
- **Empty trace:** counts as consistent when no Existence/Init constraint forces an event, unless
  `--non-empty` is given.

### Supported templates

Existence, Absence, Init; Response, Chain/Alternate Response, Not (Chain) Response; Precedence,
Chain/Alternate Precedence, Not (Chain) Precedence; (Alternate/Chain/Not/Not Chain) Succession, all
with or without data conditions. Any other template is rejected with an error. It is not silently
ignored.

### MITL encoding

The formulas are point-based over finite words, with strict operators `X Y U S F G O H` (see
`Formula`).

- **Events:** one proposition per (activity, resource, data class), meaning "starts on that
  resource, with values of that class". Exactly one event holds at each position. An activity
  without data conditions has a single class and keeps the plain name `ActivityA_R0`.
- **Activities that no constraint mentions:** one event stands for all of them, the activity and
  resource with the shortest duration. No rule tells them apart, and a longer execution is the
  shortest one followed by idle time, so one event is enough.
- **Data conditions:** an activation condition selects which events of the activity form the left
  side of the group's implication. A target condition selects which events count as targets.
- **Duration:** `e -> !F[0,d) true`. Nothing else starts while `e` runs.
- **Response family:** the window is shifted by the activation's duration, for example
  `Response[G,P]` with G on R1 (4h) and window [2,5] becomes `G_R1 -> F[6,9] (P_R0 | P_R1)`.
- **Precedence family:** the window is shifted by the target's duration, with one disjunct per
  target duration, for example `O_R2 -> (O[7,10] F_R2 | O[9,12] F_R0)`.
- **Absolute time:** `(!Y true) | O[a,b] (!Y true)`.

None of these encodings needs a punctual interval. A user window `[x,x]` would create one, and the
tool warns about it.

## Data conditions

```
bind ActivityA: integer, categorical
integer: integer between 0 and 100
categorical: c1, c2, c3
Response[ActivityA, ActivityB] |A.integer > 50 |T.categorical in (c1, c2) |2,5,h
Existence[ActivityA] |A.categorical is c3 |
```

- **Fields:** the first field is the activation condition, written with `A.<attribute>`. For the
  precedence family it is about the second argument. The second field is the target condition,
  written with `T.<attribute>`. A unary constraint has one condition, written with `A.`.
- **Syntax:** comparisons `> >= < <= = == != <>`, `is`, `is not`, `in (...)` and `not in (...)`,
  combined with `and`, `or`, `not`, `implies`, `iff`, `xor`, `nand`, `nor` and parentheses. In a
  `.decl` line `|` separates the fields, so use the words.
- **Checks:** every attribute must be bound to the activity and declared. Numbers go with
  integer/float attributes. Declared values go with enumerations, and only with `=`/`!=`/`is`/`in`.
  A condition that relates the activation to the target (`T.x = A.x`) is rejected.
- **Values:** every event carries its own attribute values, chosen freely within the declared
  domains (bounds included, integers for integer attributes). A rule applies to the events whose
  values satisfy its activation condition. Only events that satisfy the target condition count as
  its target. A unary constraint only counts the events that satisfy its condition.
- **Succession:** the first condition stays with the first activity and the second with the
  second, in both directions. So in the precedence direction the activation is the second
  activity, with the second condition.

### Data classes

For each activity, the domain of every attribute is split at the constants that the model's
conditions on that activity compare it with. Every condition gives the same result throughout a
piece, so a few values per attribute cover all cases. Two value combinations are in the same
**data class** when every condition on the activity gives the same result for both
(`DataClasses`). This is exact, not an approximation. It gives:

- **Equivalence:** `A.x > 5` and `A.x >= 6` on an integer attribute are the same condition, so
  they form one group.
- **No condition:** a condition that every value satisfies counts as none, with a warning.
- **Never holds:** a warning for a condition no value satisfies. A constraint with such an
  activation condition is never activated. Every activation of one with such a target condition
  violates it.
- **Events:** in MITL every event is one (activity, resource, data class), e.g.
  `ActivityA_R0_v2`. Witness traces show example values for each event's class.

### Grouping and chains

Target conditions do not affect the grouping. The analysis (printed before the MITL
specification) gives:

- **Shared activation activity:** for each pair of conditional groups of one activity, whether
  they *exclude each other* (no event activates both), whether one *implies* the other, or whether
  they *overlap*. It also lists every combination of groups that a single event can activate, with
  example values, including "no group" when an event can avoid all of them.
- **Chains:** a rule demands an event (its target, or the event Existence/Init requires), and that
  event's activity has activation groups. For each such group the chain is one of:
  - *always*: the demanded condition implies the activation condition;
  - *possibly*: it depends on the values of the demanded event;
  - *never*: the conditions exclude each other.

  Negative rules demand nothing.
- **Endless chains:** a cycle of *always* chains in one direction of time, for example
  `Response[A, B] | |T.x > 5 |` with `Chain Response[B, A] |A.x > 3 | |`. No finite trace
  contains an event that activates one of these groups, so such events must not occur.
  - **Blocked groups:** a group that always demands such an event, or an event no value can
    provide, is reported too.
  - **Warning:** if Existence/Init requires such an event, the model is inconsistent and the
    tool says so.

The consistency check itself does not rely on this analysis. Each event carries its data class, so
the MITL formula already captures these interactions exactly:

- **Chains:** a demanded target may activate further rules.
- **Shared target events:** target conditions that exclude each other need separate target
  events, which takes time.
- **Negative rules:** a negative rule only forbids targets that satisfy its target condition.

## Structural consistency

The structural check asks whether *any* trace satisfies the constraints when every time window,
duration and resource is dropped. Data conditions are kept:

```
Absence[A] |A.x > 10 |       Absence[A] |A.x > 5 |
Existence[A] |A.x < 10 |     Existence[A] |A.x > 10 |
-> consistent: A (x=0)       -> inconsistent: every A with x > 10 also has x > 5
```

- **Traces:** sequences of letters, one per event. A letter is an activity with a
  [data class](#data-classes), shown with example values such as `A (x=0)`. As in the MITL
  encoding, one more letter stands for all activities that no constraint mentions; it has the name
  of the first of them. The structural check does not read the assignment, so this letter is there
  even if none of these activities has a duration.
- **Rules:** each rule is a two-state automaton over the letters (`RuleAutomaton`), with the
  semantics of the MITL encoding without windows: finite traces, strict operators. For example,
  Response is in state 1 while an activation waits for a later target.
- **Search:** the reachable combinations of rule states are computed breadth-first, as sets
  represented by binary decision diagrams (`Bdd`). If some trace exists, the result is a shortest
  one.
- **Conflict:** if no trace exists, the result is a minimal conflict: removing any one of its
  constraints makes the rest consistent. Single constraints and pairs are tried first, because
  they are cheap and easy to read. Otherwise halves, quarters, ... and finally single constraints
  are left out while the rest stays inconsistent.
- **Empty trace:** counts unless `--non-empty` is given, as in the timed check.

### What a structural conflict says about the timed model

Dropping a window usually makes a constraint weaker: a Response whose target must start within
5h certainly has a later target. If every constraint of a conflict is of this kind, the timed model
is inconsistent too, and the timed check stops with
`Result: INCONSISTENT (structural conflict, lines ...)` without running a back-end. Dropping three
kinds of windows makes the constraint stricter instead:

- the activation window of a binary constraint (the rule then applies to every activation);
- the target window of a negative constraint (`Not Response[A, B] | | |0,10,h` then forbids every
  later B);
- the window of Absence (then no occurrence is allowed at all).

If the conflict contains such a constraint, the model is checked again without all of them. A
conflict among the rest still carries over to the timed model. Otherwise the output says that only
the temporal check can decide, and the back-ends run. `--ignore-activation-windows` drops the
activation windows in the timed check as well, so they no longer count as stricter.

### Limits

Measured on random models with 15–30 activities:

- **Mixed templates, up to 90 constraints:** a few seconds. Most of these models were
  inconsistent, and small conflicts are found early.
- **Consistent models:** they need the full search. With 50 constraints it took 10–20 s; with
  100–150 constraints it exceeded the node limit.

When the limit is exceeded the result is `UNKNOWN`; `--max-nodes` raises the limit.

## Petri net

With `--petri-net net.pnml` the tool gives two results: whether the DECLARE model alone is
consistent, and whether the model is consistent together with the net. The net can make a
consistent model inconsistent, for example when it puts other activities between two activities
(`src/test/resources/fixtures/net_chain.*`):

```
net:    start --A--> p1 --H--> p2 --C--> end
model:  Existence[A], Chain Response[A, C]

Result (DECLARE model): CONSISTENT (witness of length 2)
Result (with the Petri net): INCONSISTENT (structural conflict with the Petri net, line 5: no run of
the net satisfies these constraints, even without their time windows)
```

### Semantics

- **Runs:** a trace of the combination is a complete run of the net. It starts in the initial
  marking and ends in a final marking. Every firing of a transition is one execution of its
  activity, with a resource and a duration from the assignment.
- **Sequential:** execution stays sequential, so transitions of parallel branches are interleaved.
- **Activities of the model that are not in the net** are free: they may occur anywhere, any number
  of times, as in the self-loops of the provided `DataPetriNet`.
- **Activities of the net that the model does not declare** are part of the combination. No
  constraint mentions them, but they take time, so they need a duration in the assignment.
- **Silent transitions** (ProM's `activity="$invisible$"`, or no name) take no time and leave no
  event. A routing transition with a name, such as `n41` in `a29g9AND.pnml`, is an ordinary
  activity.
- **Final markings:** from `<finalMarking>` of the places and from ProM's `<finalmarkings>`. An
  all-zero marking (ProM writes one) is skipped. If the file names none, a run is complete when no
  transition is enabled (with a warning).
- **Not supported:** data of the net (variables, guards) is ignored with a warning. Arcs other than
  normal ones are rejected. A net with more than 100,000 reachable markings is rejected, which also
  catches unbounded nets.

The result for the model alone is the check without `--petri-net`, over the model's own activities.

### How the net is checked

The net is not translated activity by activity. `NetAutomaton` turns its reachability graph into a
small automaton over the activities that constraints mention:

- **States:** the reachable markings that lie on a complete run.
- **Visible steps:** a transition of an activity that some constraint mentions. Its event is one of
  that activity's usual events (resource, data class).
- **Gaps:** a stretch of hidden activities (in the net, mentioned by no constraint) and silent
  transitions is one step, from a marking to each marking it can reach this way. It becomes one
  event `gap_<d>h`, where `d` is the shortest total duration of such a stretch. No constraint tells
  the hidden activities apart, and a longer stretch is the shortest one plus idle time, so one event
  is enough. This is the argument used for the [unconstrained activities](#mitl-encoding).
- **Fewer gaps:** two gaps in a row do no more than one. So a gap follows only the start or a
  visible step, and it leads only to a marking where a visible step or the end of the run follows.
  The exception is a model with free activities, because a free event can come between two gaps.
- **Witnesses:** a witness spells each gap out as the hidden activities on their fastest
  resources, back to back. The output then says, for example, `witness of length 10; 18 events once
  each gap is spelled out`.

The alphabet grows only by one event per gap duration, and traces get shorter. With
`a29g9AND.pnml`, the witness has 10 events instead of 18, and `--max-length` counts the 10.

Each back-end handles the automaton in its own way:

- **Z3:** encodes the automaton directly. An integer `q_i` holds the net's state before position
  `i`, with `q_0` the initial marking. Each position is either an edge from `q_i` to `q_{i+1}` with
  that event, or a free event that leaves `q` unchanged. `q_n` must be final. Before unrolling, Z3
  computes the shortest complete run of the automaton:
  - no run at all: `INCONSISTENT`;
  - longer than `--max-length`: no trace within the bound;
  - otherwise the unrolling starts at that length.

  The `Evaluator` re-checks every witness, including the run of the net.
- **MightyPPL:** needs the automaton as MITL. The states are coded in `ceil(log2 n)` propositions
  `net_state_j`; the initial marking is all false. Two invariants complete the formula:
  - "each event moves along the net": the code of the previous position (via `Y`), this position's
    code, and the event form one edge of the automaton;
  - "the run ends in a final marking".

  The size grows with the number of edges, not with the number of activities times markings. This
  encoding has only been checked against the `Evaluator`, because MightyPPL itself has not been
  run on it yet.
- **Structural check:** the net's state is tracked explicitly next to the BDD of the rule states,
  one reachable set per net state. Gaps are one letter, `(gap)`. A conflict is minimal *with the
  net*: without any one of its constraints, the rest has a run of the net. An empty conflict means
  that the net has no complete run at all. The same rules as above decide whether a structural
  conflict carries over to the timed check. For example, `a27g7XOR` with its net is structurally
  inconsistent because of `Absence[ActivityM]` with window `[0,100]` (line 44). With the window,
  the timed check finds a run that starts M at 101h.

The verbose output prints a summary of the automaton, both structural checks, and both MITL
specifications. The one with the net lists the edges of the automaton.

On the three sample models with their nets (18, 23 and 42 reachable markings), both checks take
2.4–3.6 s in total with Z3, JVM start included. All six results are consistent; the structural check of `a27g7XOR`
with its net is the one described above.

## Back-ends

### `z3`: bounded, gives witnesses

`Z3BoundedChecker` unrolls the specification for traces of 1..k events. Timestamps are real
variables (linear real arithmetic in Z3, via `tools.aqua:z3-turnkey`, which runs on Windows).

- **Consistent:** a real witness. Every witness is re-checked by the independent `Evaluator`
  before it is reported.
- **No trace found:** means no witness with at most k events. It is **not a proof** for longer
  traces.

### `mightyppl`: complete, no witness

[MightyPPL](https://github.com/hsimho/MightyPPL) translates MITL with past operators into timed
automata and checks emptiness on finite timed words (`--fin`). Its semantics are the ones used here:
point-based, strict operators, words starting at time 0, non-decreasing timestamps. Both answers are
proofs. `MightyPplWriter` exports the specification:

- the "exactly one event per position" axioms are added
- `X_I φ` is written `false U_I φ` and `Y_I φ` is written `false S_I φ`
- proposition names start with a lower-case letter
- everything is fully parenthesised

`both` runs Z3 first (for a witness), then MightyPPL (for a proof when Z3 finds nothing). If they
contradict each other, the exit code is 3.

Building MightyPPL needs Linux (or WSL) and no root:

```
bash tools/mightyppl/build-mightyppl.sh     # -> ~/mitl/MightyPPL/build/mitppl
```

The script pins the dependency commits (MoniTAal, PARDIBAAL, BuDDy, the ANTLR 4.13.1 runtime). It
downloads CMake, the Boost headers and the ANTLR jar if they are missing. Then run it:

- **Linux:** `--mightyppl-cmd mitppl` (on the `PATH`).
- **WSL** (the formula path is translated automatically):
  `--mightyppl-cmd "wsl.exe -d Ubuntu-24.04 -- /home/<user>/mitl/MightyPPL/build/mitppl"`
- **Docker** (formula sent on standard input):
  ```
  docker build -t declare-consistency/mightyppl tools/mightyppl
  --mightyppl-cmd "docker run --rm -i declare-consistency/mightyppl {stdin}"
  ```

## Not yet done

- Conditions that relate activation and target (`T.x = A.x`).
- A dedicated treatment of chains, beyond reporting them. The MITL check already handles them.
- Parallel execution on different resources (currently sequential).
- Witness traces from MightyPPL (it only gives a verdict). Z3 provides them up to the bound.
- Data of the Petri net (variables, guards). Running MightyPPL on the net encoding.
