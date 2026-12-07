# DQL to SQL compiler: what went wrong, and the rule each incident left

The compiler under `src/main/java/dev/webfx/stack/orm/dql/sqlcompiler` carries read authorization: the
row scope, the read tier and the parameter numbering of every statement a client sends. Its comments say
what must hold and why. This file holds the story behind each rule: what the code did, the statement
that showed it, and what pins the fix.

A comment that ends with `(History: H-nn)` points at an entry here. Read the entry before relaxing the
rule. When a new defect is fixed, add an entry and put the pointer on the rule; do not tell the story in
the comment.

Dates are the day the defect was found or fixed, as recorded in the comment the entry was moved from.
Where a comment gave no date, the entry gives none.

| Entry | Rule it left | Where the rule lives |
|---|---|---|
| H-01 | What an alias is, is never read from how it is spelled | `SqlBuild.generatedAliases`, `joinAliases` |
| H-02 | One rendering of the FROM clause, for the statement and its count | `SqlBuild.appendFromItems` |
| H-03 | A generated alias never equals an alias the caller wrote | `SqlBuild.generateAlias`, `declareUserAlias` |
| H-04 | An alias a select declares itself is resolved before any parent is asked | `SqlBuild.getLogicalAliasBuild` |
| H-05 | A dot-path join alias may not be a name already visible | `SqlBuild.addJoinCondition2` |
| H-06 | A CTE is never emitted under the name the client gave it | `SqlBuild.cteSqlName` |
| H-07 | A scope condition does not navigate | `SqlBuild.compileScopeCondition` |
| H-08 | Statement-wide state lives in one object passed to every build | `CompilationContext` |
| H-09 | One allocator hands out every parameter slot of a statement | `ParameterAllocator`, `ExpressionSqlCompiler.positionalParameterCount` |
| H-10 | A WHERE is the author's filter and a list of conditions, every side parenthesised | `SqlClauses.where`, `detached` |
| H-11 | Every select's root is tier-checked; a comma-joined table gets the strict check | `ClientReadTier`, `SqlBuild.admitToFrom` |
| H-12 | Joins are emitted in registration order | `SqlBuild.addJoinCondition2` |
| H-13 | A CTE body does not hold its id column twice | `ExpressionSqlCompiler.buildSelect` |
| H-14 | A subquery or CTE body may be a union; every branch is built as a select of its own | `ExpressionSqlCompiler.buildSubquery`, `compileUnion`; `SelectExpression.getQuery` |
| H-15 | `x not in …` parses; a `NotIn` term that is not an `In` | `ExpressionParser.cup`, `NotIn`, `BooleanExpressionSqlCompiler` |
| H-16 | A select of a CTE is scoped in the body only; a path from a CTE's row starts on the table's own columns | `SqlBuild.admitRoot`, `addJoinCondition`; `ExpressionSqlCompiler.tableColumnsOf` |

---

## H-01 A join was recognised by its first letter

**Fixed 2026-12-07** (`2e3949bc`).

"Is this alias a join" was answered by "does it start with `j`", because generated join aliases are
`j1`, `j2`... A caller who wrote `Person joe` had `joe` taken for a join and left out of the FROM clause.

**Rule.** The build keeps the aliases it generated, and which of them name joins, as sets. Nothing is
inferred from spelling, since a caller may spell an alias any way.

## H-02 The count SQL had its own copy of the FROM clause

**Fixed 2026-12-07** (`0f963496`).

The statement and its `select count(*)` each rendered the FROM clause from their own code. The count's
copy had no branch for a lateral subquery: it looked the lateral's alias up as a table, found none, and
threw a `NullPointerException`. The count is rendered for every select, so every select with a lateral
failed.

**Rule.** `appendFromItems` is the one rendering, used by both. It is also where the admission tripwire
sits, so the count cannot read a table the statement did not admit.

**Pinned by** `scripts/checks/account-read-scope` in the aggregate repository.

## H-03 A caller's alias could capture a scope rule's correlation

**Security review, 2026-12-07** (`2e3949bc`).

SQL resolves a name to the innermost select that declares it. A scope condition correlates its subquery
to the row it filters by emitting that row's alias inside the subquery (the `this` term). The subquery's
own alias was generated from its depth alone. So a caller who named the scoped row `tt1` got the
correlation `tt1.person_id = tt1.id`, bound entirely to the subquery's row: a test that no longer
depended on the row being scoped. A rule that names its own alias (`select Person p ...`) met the same
end against a caller's `Person p`.

**Rule.** Two rules, stated above `SqlBuild.generateAlias`:

1. a generated alias is never one a caller wrote anywhere in the statement, nor one already visible;
2. a caller's alias keeps its spelling unless it collides with a visible generated alias, or, inside a
   scope condition, with any visible alias. It is then emitted under a generated alias and the written
   name stays a logical alias.

Outside a scope condition, a caller alias that repeats an enclosing caller alias is left alone. That is
ordinary shadowing, and renaming it would change the SQL of statements that are correct.

**Pinned by** `ClientReadScopeCheck`.

## H-04 A comma-join alias was resolved in the parent select

**Security review, 2026-12-06.**

A comma-joined table recorded no logical alias, so looking its alias up climbed to the parent selects,
and a parent's alias of the same name won. SQL does the opposite: the innermost declaration wins.

Through a server scope rule this was a hole. The rule
`(select p.id from Person p, Person o where o.frontendAccount=...)`, injected under a client statement
`with o as (...) select ... from o`, compiled every `o.` of the rule to the client's CTE row. The client
chose which persons passed the scope.

**Rule.** An alias a select declares itself (a comma-joined table, a CTE reference, a lateral) is
resolved in that select before any parent is asked.

**Pinned by** `scripts/checks/account-read-scope` and `ClientReadScopeCheck`.

## H-05 A dot-path alias could rename the select's own row

**Security review, 2026-12-07** (`2e3949bc`).

An alias written on a dot path, `d.[person as p]`, names the join. It was recorded unchecked, so it could
be the select's own alias. `select ... from Document d where d.[person as d].email=$1` mapped `d` to the
person join. Every column the compiler emitted for the document row afterwards went to the person row
instead, including the scope condition's, which is compiled after the caller's where: the SQL held
`... and (j2.organization=5)` for a rule that scopes documents by organization.

**Rule.** A dot-path alias that is already visible is refused. It is not renamed: unlike a table alias,
there is nothing to emit under another name, and a statement that reuses a visible name for a join has
two meanings for it.

**Pinned by** `ClientReadScopeCheck`.

## H-06 A client's CTE could stand in for a real table

**Security review, 2026-12-06.**

In Postgres a CTE name hides a table of the same name everywhere in the statement, subqueries included,
and unquoted names fold to lower case. Scope conditions read their tables by bare name (`from person as
p`, `from document as tt1`, `from cart ...`). A client may name a CTE anything. So
`with document as (select <any person id> as person_id, <own cart id> as cart_id ...) select ... from
Person` made the guest rule's `from document` read the client's row, and returned any person.

The alias rule of H-04 cannot see this. It happens in Postgres's own name resolution, not in DQL's.

**Rule.** `cteSqlName` emits every CTE under a quoted name containing a colon, which cannot equal any
unquoted table name. The WITH prefix and every FROM that reads the CTE go through that one method.

## H-07 A scope condition that navigated broke at execution

**Found by** the last case of `ChatReadScopeCheck`.

A scope condition holding a dot path registers a join while it is being compiled. When the scoped table
was itself reached by a join, the navigated join was appended after the join whose ON clause used it:

```sql
join message j2 on j2.id=r.message_id and (j4.viewer_person_id=$3)
join conversation j4 on j4.id=j2.conversation_id
```

Postgres rejects this with `missing FROM-clause entry for table "j4"`. It failed closed, but at
execution, with an error that looks like a syntax problem.

**Rule.** A navigating scope condition is refused by name at compile time, at a join and at a select
root alike. At a root it would compile to correct SQL; it is refused there too so that a rule cannot
pass every test that reads its entity as a root and then throw the first time a statement joins it.

## H-08 "Which builds are one statement" had three answers

**Replaced 2026-12-07** (`f12135b5`).

The scope token and the parameter list were thread-locals, opened and closed around each entry point and
joined by any root build that found one open. The rest of the statement's state sat on the root build
and was reached through the parent chain, which a CTE body or a lateral subquery does not have. Each
arrangement needed its own rule for which builds belong to one statement, and each had been wrong at
least once: a list of names per root, a lateral whose names were dropped, a write that opened no list.

A related defect: the parser kept a resolver on a thread-local stack and did not pop it when a parse
threw, so a failed parse changed how the next statement on that thread was parsed (`0f963496`).

One SQL difference came with the fix. The aliases a caller wrote were kept per root build, so a lateral
subquery numbered its table `t1` under an outer `Document t1` and shadowed it. They are now kept for the
whole statement.

**Rule.** A build has the `CompilationContext` it was created with, and one created without cannot
compile. New statement-wide state goes in the context, never in a static or on the root build.

**Pinned by** `scripts/checks/dql-sql-corpus`, which also re-renders after its refused statements to
prove nothing is left on the thread.

## H-09 Two counters over the same parameter slots

**Found 2026-12-06 and 2026-12-07** (`0f963496`).

Each of these put two values in one `$n`:

- a list of names per root build: a CTE body and the main select both emitted `$1`, for different caller
  terms (2026-12-06);
- a count of unnamed `?` per root;
- unnamed `?` and named parameters numbered by separate counters: `event=? and ref=?r` emitted `$1` for
  both;
- a write numbered its names from 1 while also using `$1`: `update Document set ref=?r where id=$1`
  emitted `$1` for both. The count of a write's `$n` had been left at 0 on the argument that a write
  carries parameters in a clause the walk did not read;
- the walk that counts `$n` missed four places a parameter can sit: inside a function call, under an
  `as`, in an aggregate's order by, in a lateral nested in a subquery. `lower(ref)=lower($1) and ref=?r`
  emitted `$1` twice (2026-12-07).

**Rule.** One `ParameterAllocator` per statement hands out every slot. Unnamed `?` and names may not meet
in one statement. A slot handed to a name that a `$n` also uses is refused (`refuseSlotCollision`), so a
walk that misses a place yields a refusal and not a wrong binding.

**Pinned by** `ParameterNumberingCheck`.

## H-10 The WHERE clause was edited as text

**The `or` case was missed until 2026-11-29. The structure dates from 2026-12-07** (`e8f7c7db`).

A read-scope condition was added to a WHERE by inserting a parenthesis into the buffer at an offset
remembered from before the filter was compiled, then appending. Before the parenthesis existed, a filter
with a top-level `or` followed by a bare `and (scope)` read as `A or (B and scope)`. The scope bound the
last disjunct only, so `where <anything> or <anything>` read the whole table. That is the side an
attacker writes.

Two smaller things were done the same way. Compiling an expression aside was two copies of "swap a
clause's buffer in the map, compile, read it, swap it back", one with no `finally`. And the kind of
statement was read off which buffers happened to exist.

**Rule.** A WHERE is the author's filter plus a list of conditions, and `SqlClauses.where` parenthesises
every side whenever there is a condition. `detached` is the one way to compile aside. The build knows
its statement kind. `SqlBuild.andWhere` refuses a condition once the SQL has been rendered.

## H-11 A table could be read without being the main select's root

Two statements showed that checking the main select's root is not enough.

- `with l as (select id from Letter) select ... from Event` named a back-office class in a statement a
  caller with no session ran. The gate that reads a statement's shape took only the main select's root.
- `select p.email from Event e, Person p` read every person unscoped. A comma-joined table gets no scope
  condition, and no policy keyed on the statement's root sees it.

**Rule.** The tier is asked once per select the compiler builds: the main select, each CTE body, each
union branch, every subquery. A comma-joined table gets the strict check: only a class that needs no
governance at all may enter that way. Since `b8209233` both are cases of `SqlBuild.admitToFrom`, and a
FROM clause holding a table that did not pass it is not rendered.

**Pinned by** `ClientReadTierCheck`.

## H-12 Join order depended on a hash

Joins were kept in a `HashMap`, so their order in the FROM clause was arbitrary. Postgres reorders only
the first `join_collapse_limit` (8) relations freely. In a query with more, a hash-random order could
push a join that drives the query, such as an account-scoping person join referenced early in the select,
out of the planner's reach.

**Rule.** Joins are kept in a `LinkedHashMap` and emitted in the order they were registered:
select-clause joins first, where-clause joins last.

## H-13 A CTE body that selected `id` could not be read

**Found 2026-12-07**, by running statements against staging through the CLI.

The compiler adds the id column to every select. A CTE body that also selects `id` was compiled to
`select t1.id, t1.id from ...`, so the CTE held two columns of the same name. Postgres refused the main
select's `select t1.id from "cte:d" as t1` with error 42702, "column reference id is ambiguous". The
statement `with d as (select id from Document where event=$1) select id from d` failed for every caller.
It failed closed.

A select that is not a CTE body can hold the column twice without harm: its columns are read by
position.

**Rule.** In a CTE body the added id column is left out when the fields already emit that same column.
The comparison is made on the compiled SQL, since `id`, `d.id` and a model field mapped to the key are
different expressions for one column.

**Pinned by** `scripts/checks/dql-sql-corpus`.

## H-14 A union inside a statement (2026-12-07)

Until this date a union could only be a whole statement. The account rule `frontendAccount=X or
accountPerson in (…)` cannot use an index as one `or`; split into
`id in (select … where frontendAccount=X union select … where accountPerson in (…))` each half can
(measured on staging: 2.8 s as an `or`, 63 ms as a union subquery, an index scan in each branch). So a
subquery operand - `(…)`, `in (…)`, `exists(…)` - and a CTE body may now be a union of selects.

Nothing new decides what a branch may read. A branch is built by the same `buildSelect` as a lone
subquery or CTE body: its root passes `SqlBuild.admitToFrom`, so it is tier-checked and given its scope
condition on its own, and it takes its parameter slots from the statement's one allocator. A union with
an unscoped branch would otherwise be the way round every rule: `in (select <mine> union select
<anyone's>)`.

**Rule.** `SelectExpression` holds a `Select` or a `Union` and has no accessor returning one select;
a CTE entry's body is likewise one or the other. Code that walks a statement must handle both, and code
that assumed a select fails on the cast or does not compile - it cannot read the first branch and pass
the rest. The two walkers in `webfx-stack-orm-dql-query-interceptor` (`CapabilityColumnWalk`,
`DqlClientReadShaper`) walk every branch.

**Not done.** A union as the main select of a WITH; a union-level limit/offset (parenthesise a branch
to limit it).

**Pinned by** `ClientReadScopeCheck`, `ClientReadTierCheck`, `ParameterNumberingCheck`; and, on the real
model, `scripts/checks/account-read-scope`, `client-read-guard` and `dql-sql-corpus`.

## H-15 `not in` (2026-12-07)

`x not in (…)` was a parse error ("Couldn't repair and continue parse"), though `x not like …` parsed;
the way to write it was `!(x in (…))`. Six read-scope probes written with `not in` were refused on
staging for that reason alone.

It now parses, for every right side `in` takes: a parameter, a list, a subquery, a union subquery, and
a server term supplying several values. The SQL reads as the DQL does: `x not in (…)`, and
`x<>all($n)` for a bare array parameter (where `in` gives `x=any($n)`). `NotInBuilder` refuses what
`InBuilder` refuses, so `id not in organization` is a parse error as `id in organization` is.

**Rule.** `NotIn` is a term of its own and does not extend `In`. Two interceptors ask `instanceof In`
to learn that a condition bounds the rows it matches (`DqlClientReadShaper`, and `bindsAnyRows` in the
submit interceptor, which is what tells a bounded `delete … where id in (1, 2)` from an unbounded one);
`id not in (1, 2)` bounds nothing and must not answer yes. Its operands are walked like those of any
binary term, so a subquery under it is tier-checked, scoped and column-checked as under `in`.

A first version built `Not(In(…))` and emitted `not (x in (…))` (`a9b943d9`); the term was added so the
SQL stays close to the statement.

**The null trap is SQL's, unchanged.** `x not in (select y …)` is true for no row at all once the
subquery returns a single null `y`, and null for a row whose `x` is null: filter the nulls in the subquery
(`where y!=null`), or write `!exists(…)`. A scope rule added to the subquery removes rows from it,
which makes `not in` true for MORE outer rows - the outer select carries its own scope, so those are
still only rows the caller may read.

**Pinned by** `ClientReadTierCheck`, `ParameterNumberingCheck`, `ClientReadScopeCheck`; and, on the real
model, ten statements in `scripts/checks/dql-sql-corpus`.

## H-16 A select of a CTE was scoped twice, and the second time on columns it does not have (2026-12-07)

**From a staging probe.** A member ran
`with a as (select id from Attendance where …) select count(1) as n from a` and Postgres answered
`column t1.document_line_id does not exist` (42703).

A CTE named after a comma (`from Document d, a`) entered the FROM clause as a `CTE_REFERENCE`, which
asks nothing. A CTE that the select is OF (`from a`) entered as a `ROOT`, with the class of the CTE's
body: so Attendance's rule was compiled against the CTE's row, which holds what the body selected -
`id`. It failed closed, for every scoped caller and every such statement, unless the body happened to
select the rule's columns - and then the rule ran twice.

**Rule.** A select of a CTE admits its root as the `CTE_REFERENCE` it is. The rows are the body's, and
the body is a select of the table, admitted as a `ROOT`: tier-checked and scoped there, once.

**What that rests on, and what was missing.** A join is not tier-checked, and a class reached only
through its owner has no rule of its own: the foreign key of a row the caller may read is the
authorization. A CTE's row carries no such guarantee. Its body may name any value after a foreign-key
column - `with a as (select id, 5 as cart_id from Document) select cart.uuid from a` compiled to
`left join cart j2 on j2.id=t1.cart_id`, the cart the caller chose - and a union body can put one
there by position under a name its first branch took from the table. The second scoping did not stop
this: the caller only had to select the rule's own column beside the made-up one. A joined class with a
rule of its own (Person) was still narrowed in the join's ON; one without was not.

**Rule.** For a scoped caller, a path from a CTE's row may start only on a column the body selected
from the table as it stands (`tableColumnsOf`): the body is one select, of a table, ungrouped, and the
column is a persistent field of the selected row under no alias. Nothing qualifies in a union body, in
a body that reads another CTE, or under a name the body also gives to an `as` column. Everything else
is refused when the join is registered, with a message that says to follow the path inside the body.
Narrow on purpose: a column left out costs a refused path; a column let in is a join on a value the
caller wrote. A statement with no scope token is untouched.

**Not changed.** A path from a LATERAL subquery's row (`x.cart.uuid`) compiles to a column of a join
that is never added to the FROM clause, and Postgres refuses it - closed, but by accident.

**Pinned by** `scripts/checks/account-read-scope` (the select of a CTE for a member and a guest; eight
made-up-column shapes for a member, a guest and a back-office caller) and eight statements in
`scripts/checks/dql-sql-corpus`. Not by the mock checks in this module: their model cannot read a CTE.
