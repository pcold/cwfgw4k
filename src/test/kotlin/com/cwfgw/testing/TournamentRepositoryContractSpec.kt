package com.cwfgw.testing

import com.cwfgw.db.Transactor
import com.cwfgw.golfers.GolferId
import com.cwfgw.result.Result
import com.cwfgw.seasons.SeasonId
import com.cwfgw.tournaments.FakeTournamentRepository
import com.cwfgw.tournaments.GolferFinish
import com.cwfgw.tournaments.HoleScore
import com.cwfgw.tournaments.NewTournament
import com.cwfgw.tournaments.NewTournamentResult
import com.cwfgw.tournaments.RoundScorecard
import com.cwfgw.tournaments.Tournament
import com.cwfgw.tournaments.TournamentFilter
import com.cwfgw.tournaments.TournamentId
import com.cwfgw.tournaments.TournamentRepository
import com.cwfgw.tournaments.TournamentResult
import com.cwfgw.tournaments.TournamentResultId
import com.cwfgw.tournaments.TournamentStatus
import com.cwfgw.tournaments.UNIQUE_PGA_TOURNAMENT_ID
import com.cwfgw.tournaments.UpdateTournamentRequest
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

private fun masters(seasonId: SeasonId): NewTournament =
    NewTournament(
        pgaTournamentId = "evt-401",
        name = "Masters",
        seasonId = seasonId,
        startDate = LocalDate.parse("2026-04-09"),
        endDate = LocalDate.parse("2026-04-12"),
    )

private val COMPLETED = UpdateTournamentRequest(status = TournamentStatus.Completed)

private val RESULT_ORDER: Comparator<TournamentResult> =
    compareBy<TournamentResult, Int?>(nullsLast()) { it.position }.thenBy(POSTGRES_UUID_ORDER) { it.id.value }

private suspend fun ContractSubject<TournamentRepository>.namesFound(filter: TournamentFilter): List<String> =
    tx.get { repository.findAll(filter) }.map { it.name }

class TournamentRepositoryContractSpec : FunSpec({
    val postgres = postgresHarness()
    val tx = Transactor(postgres.dsl, postgres.maxPoolSize)
    val cases = tournamentRowContract + tournamentResultContract

    runContract("Postgres", cases) { ContractSubject(tx, TournamentRepository(), PostgresSeeds(tx)) }
    runContract("fake", cases) {
        val ids = signStraddlingUuids()
        val fake =
            FakeTournamentRepository(
                idFactory = { TournamentId(ids()) },
                resultIdFactory = { TournamentResultId(ids()) },
            )
        ContractSubject(FakeTransactor(), fake, FakeSeeds)
    }
})

private val tournamentRowContract: List<ContractCase<TournamentRepository>> =
    listOf(
        ContractCase("a created tournament starts upcoming at a 1.0000 multiplier and reads back by either id") {
            val request = masters(seeds.season())

            val created = tx.update { repository.create(request) }

            created.status shouldBe TournamentStatus.Upcoming
            created.payoutMultiplier.toPlainString() shouldBe "1.0000"
            created.isTeamEvent shouldBe false
            tx.get { repository.findById(created.id) } shouldBe created
            tx.get { repository.findByPgaTournamentId("evt-401") } shouldBe created
            tx.get { repository.findById(TournamentId(UUID.randomUUID())) }.shouldBeNull()
        },
        ContractCase("findByIdForUpdate reads the row findById does, and null for an unknown id") {
            val request = masters(seeds.season())
            val created = tx.update { repository.create(request) }

            tx.update { repository.findByIdForUpdate(created.id) } shouldBe created
            tx.update { repository.findByIdForUpdate(TournamentId(UUID.randomUUID())) }.shouldBeNull()
        },
        ContractCase("findByPgaTournamentIdsForUpdate reads the rows on those ids in id order, skipping unknown ids") {
            val seasonId = seeds.season()
            val masters = tx.update { repository.create(masters(seasonId)) }
            val open = tx.update { repository.create(masters(seasonId).copy(pgaTournamentId = "evt-402")) }
            val idOrder = listOf(masters, open).sortedWith(compareBy(POSTGRES_UUID_ORDER) { it.id.value })

            tx.update { repository.findByPgaTournamentIdsForUpdate(listOf("evt-402", "evt-404", "evt-401")) } shouldBe
                idOrder
            tx.update { repository.findByPgaTournamentIdsForUpdate(emptyList()) }.shouldBeEmpty()
        },
        ContractCase("findByPgaTournamentIds reads only the rows on the ids asked for, and takes no lock") {
            val seasonId = seeds.season()
            val masters = tx.update { repository.create(masters(seasonId)) }
            tx.update { repository.create(masters(seasonId).copy(pgaTournamentId = "evt-402")) }
            val open = tx.update { repository.create(masters(seasonId).copy(pgaTournamentId = "evt-403")) }

            val found = tx.read { repository.findByPgaTournamentIds(listOf("evt-403", "evt-404", "evt-401")) }

            found shouldContainExactlyInAnyOrder listOf(masters, open)
            tx.read { repository.findByPgaTournamentIds(emptyList()) }.shouldBeEmpty()
        },
        ContractCase("a payout multiplier comes back at the column's four decimal places") {
            val doubled = masters(seeds.season()).copy(payoutMultiplier = BigDecimal(2))
            val halfAgain = UpdateTournamentRequest(payoutMultiplier = BigDecimal("1.5"))

            val created = tx.update { repository.create(doubled) }
            val updated = tx.update { repository.update(created.id, halfAgain) }

            created.payoutMultiplier.toPlainString() shouldBe "2.0000"
            updated?.payoutMultiplier?.toPlainString() shouldBe "1.5000"
        },
        ContractCase("a second tournament on a taken pga id is outraced") {
            val seasonId = seeds.season()
            tx.update { repository.create(masters(seasonId)) }

            tx.updateUnlessOutraced(UNIQUE_PGA_TOURNAMENT_ID) { repository.create(masters(seasonId)) } shouldBe
                Result.Err(Outraced)
            namesFound(TournamentFilter()) shouldContainExactly listOf("Masters")
        },
        ContractCase("findAll filters by season and status, ordered by start date then creation") {
            val seasonId = seeds.season()
            val april = masters(seasonId).copy(pgaTournamentId = null)
            val elsewhere = april.copy(name = "Elsewhere", seasonId = seeds.season())
            tx.update { repository.create(april.copy(name = "Later", startDate = LocalDate.parse("2026-05-01"))) }
            tx.update { repository.create(april.copy(name = "First")) }
            val second = tx.update { repository.create(april.copy(name = "Second")) }
            tx.update { repository.create(elsewhere) }
            tx.update { repository.update(second.id, COMPLETED) }

            namesFound(TournamentFilter(seasonId)) shouldContainExactly listOf("First", "Second", "Later")
            namesFound(TournamentFilter(seasonId, statuses = setOf(TournamentStatus.Completed))) shouldContainExactly
                listOf("Second")
            namesFound(TournamentFilter()) shouldContainExactly listOf("First", "Second", "Elsewhere", "Later")
        },
        ContractCase("findAll orders a same-date multi-event by week before creation") {
            val unlinked = masters(seeds.season()).copy(pgaTournamentId = null)
            tx.update { repository.create(unlinked.copy(name = "Opposite field", week = "8b")) }
            tx.update { repository.create(unlinked.copy(name = "Main event", week = "8a")) }

            namesFound(TournamentFilter(unlinked.seasonId)) shouldContainExactly
                listOf("Main event", "Opposite field")
        },
        ContractCase("findBySeasons groups only the seasons asked for, any status, each in findAll's order") {
            val (first, second, unasked) = List(3) { seeds.season() }
            listOf(first, second, unasked).forEach { seasonId ->
                val unlinked = masters(seasonId).copy(pgaTournamentId = null)
                tx.update {
                    repository.create(unlinked.copy(name = "Later", startDate = LocalDate.parse("2026-05-01")))
                }
                tx.update { repository.create(unlinked.copy(name = "Opposite field", week = "8b")) }
                val main = tx.update { repository.create(unlinked.copy(name = "Main event", week = "8a")) }
                tx.update { repository.update(main.id, COMPLETED) }
            }
            val unscheduled = seeds.season()

            val grouped = tx.get { repository.findBySeasons(listOf(first, second, unscheduled)) }

            grouped.mapValues { (_, tournaments) -> tournaments.map { it.name } } shouldBe
                listOf(first, second).associateWith { listOf("Main event", "Opposite field", "Later") }
            grouped.forEach { (seasonId, tournaments) ->
                tournaments.map { it.seasonId }.distinct() shouldBe listOf(seasonId)
            }
            tx.get { repository.findBySeasons(emptyList()) } shouldBe emptyMap()
        },
        ContractCase("findAll keeps every status in the set, and an empty set matches nothing") {
            val seasonId = seeds.season()
            val unlinked = masters(seasonId).copy(pgaTournamentId = null)
            TournamentStatus.entries.forEach { status ->
                tx.update {
                    val created = repository.create(unlinked.copy(name = status.value))
                    repository.update(created.id, UpdateTournamentRequest(status = status))
                }
            }
            val unfinalized =
                TournamentFilter(seasonId, statuses = setOf(TournamentStatus.Upcoming, TournamentStatus.InProgress))

            namesFound(unfinalized) shouldContainExactly unfinalized.statuses.map { it.value }
            namesFound(TournamentFilter(seasonId, statuses = emptySet())).shouldBeEmpty()
        },
        ContractCase("findAll's start-date bounds are strict, startsOn is exact, and they combine") {
            val seasonId = seeds.season()
            val unlinked = masters(seasonId).copy(pgaTournamentId = null)
            val (early, middle, late) = listOf("2026-04-01", "2026-04-09", "2026-05-01").map(LocalDate::parse)
            listOf(early, middle, late).forEach { date ->
                tx.update { repository.create(unlinked.copy(name = date.toString(), startDate = date)) }
            }

            namesFound(TournamentFilter(seasonId, startsBefore = middle)) shouldContainExactly listOf("2026-04-01")
            namesFound(TournamentFilter(seasonId, startsAfter = middle)) shouldContainExactly listOf("2026-05-01")
            namesFound(TournamentFilter(seasonId, startsBefore = late, startsAfter = early)) shouldContainExactly
                listOf("2026-04-09")
            namesFound(TournamentFilter(seasonId, startsOn = middle)) shouldContainExactly listOf("2026-04-09")
            namesFound(TournamentFilter(seasonId, startsOn = middle, startsAfter = middle)).shouldBeEmpty()
        },
        ContractCase("update changes only the fields it carries, and answers null for an unknown id") {
            val request = masters(seeds.season()).copy(courseName = "Augusta", week = "15")
            val created = tx.update { repository.create(request) }
            val rename = UpdateTournamentRequest(name = "The Masters", isTeamEvent = true)

            val renamed = tx.update { repository.update(created.id, rename) }

            renamed shouldBe created.copy(name = "The Masters", isTeamEvent = true)
            tx.update { repository.update(created.id, UpdateTournamentRequest()) } shouldBe renamed
            tx.update { repository.update(TournamentId(UUID.randomUUID()), rename) }.shouldBeNull()
        },
        ContractCase("reset returns a tournament to upcoming, sets its auto-finalize flag and drops its warnings") {
            val seasonId = seeds.season()
            val created = tx.update { repository.create(masters(seasonId)) }
            created.autoFinalize shouldBe true
            tx.update {
                repository.update(created.id, COMPLETED)
                repository.storeImportWarnings(warningsNaming(created))
            }

            val withoutAuto = tx.update { repository.reset(created.id, autoFinalize = false) }

            withoutAuto shouldBe created.copy(autoFinalize = false)
            tx.get { repository.findById(created.id) } shouldBe withoutAuto
            tx.get { repository.getImportWarnings(listOf(created.id)) } shouldBe emptyMap()
            tx.update { repository.reset(created.id, autoFinalize = true) } shouldBe created
            tx.update { repository.reset(TournamentId(UUID.randomUUID()), autoFinalize = true) }.shouldBeNull()
        },
        ContractCase("import warnings read back by tournament, the last import's replacing the one before") {
            val seasonId = seeds.season()
            val (warned, clean, unasked) =
                tx.update {
                    listOf("Masters", "Heritage", "Sony Open").map { name ->
                        repository.create(masters(seasonId).copy(pgaTournamentId = null, name = name))
                    }
                }
            tx.update {
                repository.storeImportWarnings(warningsNaming(warned))
                repository.storeImportWarnings(warningsNaming(warned, "Sam Burns"))
                repository.storeImportWarnings(warningsNaming(unasked))
            }

            tx.get { repository.getImportWarnings(listOf(warned.id, clean.id)) } shouldBe
                mapOf(warned.id to warningsNaming(warned, "Sam Burns"))
            tx.get { repository.getImportWarnings(emptyList()) } shouldBe emptyMap()
        },
        ContractCase("resetSeasonTournaments drops the season's import warnings and keeps each auto-finalize flag") {
            val seasonId = seeds.season()
            val otherSeason = seeds.season()
            val mine = tx.update { repository.create(masters(seasonId)) }
            val other = tx.update { repository.create(masters(otherSeason).copy(pgaTournamentId = null)) }
            tx.update {
                repository.reset(mine.id, autoFinalize = false)
                listOf(mine, other).forEach { repository.storeImportWarnings(warningsNaming(it)) }
            }

            tx.update { repository.resetSeasonTournaments(seasonId) }

            tx.get { repository.findById(mine.id) }?.autoFinalize shouldBe false
            tx.get { repository.getImportWarnings(listOf(mine.id, other.id)) }.keys shouldBe setOf(other.id)
        },
        ContractCase("resetSeasonTournaments returns the season's tournaments to upcoming and counts them") {
            val seasonId = seeds.season()
            val otherSeason = seeds.season()
            val mine = tx.update { repository.create(masters(seasonId)).also { repository.update(it.id, COMPLETED) } }
            val other = tx.update { repository.create(masters(otherSeason).copy(pgaTournamentId = null)) }
            tx.update { repository.update(other.id, COMPLETED) }

            tx.update { repository.resetSeasonTournaments(seasonId) } shouldBe 1

            tx.get { repository.findById(mine.id) }?.status shouldBe TournamentStatus.Upcoming
            tx.get { repository.findById(other.id) }?.status shouldBe TournamentStatus.Completed
        },
    )

private val tournamentResultContract: List<ContractCase<TournamentRepository>> =
    listOf(
        ContractCase("upserting a golfer's result again replaces its fields and keeps its id") {
            val seasonId = seeds.season()
            val golfer = seeds.golfer()
            val tournament = tx.update { repository.create(masters(seasonId)) }
            val third = NewTournamentResult(golfer, position = 3)
            val winnerMissedCut = NewTournamentResult(golfer, position = 1, madeCut = false)

            val first = tx.update { repository.upsertResult(tournament.id, third) }
            val replaced = tx.update { repository.upsertResult(tournament.id, winnerMissedCut) }

            replaced shouldBe first.copy(position = 1, madeCut = false)
            tx.get { repository.getResults(tournament.id) } shouldContainExactly listOf(replaced)
        },
        ContractCase("scorecards read back by golfer apart from the results, and an upsert replaces them") {
            val seasonId = seeds.season()
            val (carded, uncarded) = listOf(seeds.golfer(), seeds.golfer())
            val tournament = tx.update { repository.create(masters(seasonId)) }
            val birdieOnOne =
                listOfNotNull(RoundScorecard.of(1, listOf(HoleScore(hole = 1, par = 4, strokes = 3))) { 4 })
            val doubleOnEighteen =
                listOfNotNull(RoundScorecard.of(2, listOf(HoleScore(hole = 18, par = 5, strokes = 7))) { 4 })
            val carding = NewTournamentResult(carded, position = 1, scorecards = birdieOnOne)

            val result = tx.update { repository.upsertResult(tournament.id, carding) }
            tx.update { repository.upsertResult(tournament.id, NewTournamentResult(uncarded, position = 2)) }

            tx.get { repository.getScorecards(tournament.id, carded) } shouldBe birdieOnOne
            tx.get { repository.getScorecards(tournament.id, uncarded) }.shouldBeEmpty()
            tx.get { repository.getResults(tournament.id) }.first() shouldBe result
            tx.update { repository.upsertResult(tournament.id, carding.copy(scorecards = doubleOnEighteen)) }
            val replaced = tx.get { repository.getScorecards(tournament.id, carded) }
            replaced shouldBe doubleOnEighteen
            replaced.single().total shouldBe 7
        },
        ContractCase("scorecards are kept per tournament, and an uncarded golfer is not listed as having any") {
            val seasonId = seeds.season()
            val (carded, uncarded, noResult) = List(3) { seeds.golfer() }
            val tournament = tx.update { repository.create(masters(seasonId)) }
            val other = tx.update { repository.create(masters(seasonId).copy(pgaTournamentId = "evt-402")) }
            val birdieOnOne =
                listOfNotNull(RoundScorecard.of(1, listOf(HoleScore(hole = 1, par = 4, strokes = 3))) { 4 })
            val carding = NewTournamentResult(carded, position = 1, scorecards = birdieOnOne)
            tx.update { repository.upsertResult(tournament.id, carding) }
            tx.update { repository.upsertResult(tournament.id, NewTournamentResult(uncarded, position = 2)) }
            tx.update { repository.upsertResult(other.id, NewTournamentResult(carded, position = 1)) }

            tx.get { repository.findGolfersWithScorecards(tournament.id) } shouldBe setOf(carded)
            tx.get { repository.findGolfersWithScorecards(other.id) }.shouldBeEmpty()
            tx.get { repository.getScorecards(other.id, carded) }.shouldBeEmpty()
            tx.get { repository.getScorecards(tournament.id, noResult) }.shouldBeEmpty()
        },
        ContractCase("a pair's scorecards are read by its own key in its own tournament") {
            val seasonId = seeds.season()
            val (partner, teammate, rival) = List(3) { seeds.golfer() }
            val tournament = tx.update { repository.create(masters(seasonId)) }
            val other = tx.update { repository.create(masters(seasonId).copy(pgaTournamentId = "evt-402")) }
            val (birdie, bogey) =
                listOf(3, 5).map { strokes ->
                    listOfNotNull(RoundScorecard.of(1, listOf(HoleScore(hole = 1, par = 4, strokes = strokes))) { 4 })
                }
            val pair = NewTournamentResult(partner, position = 1, pairKey = "team:401", scorecards = birdie)
            val rivals = NewTournamentResult(rival, position = 2, pairKey = "team:402", scorecards = bogey)
            tx.update {
                listOf(rivals, pair, pair.copy(golferId = teammate)).forEach {
                    repository.upsertResult(tournament.id, it)
                }
            }

            tx.get { repository.getPairScorecards(tournament.id, "team:401") } shouldBe birdie
            tx.get { repository.getPairScorecards(tournament.id, "team:402") } shouldBe bogey
            tx.get { repository.getPairScorecards(tournament.id, "team:403") }.shouldBeEmpty()
            tx.get { repository.getPairScorecards(other.id, "team:401") }.shouldBeEmpty()
        },
        ContractCase("results order by position with the unplaced last, ties by id as Postgres orders uuid") {
            val seasonId = seeds.season()
            val tournament = tx.update { repository.create(masters(seasonId)) }

            val upserted =
                listOf(null, 2, null, 1, 2, null).map { position ->
                    val entry = NewTournamentResult(seeds.golfer(), position)
                    tx.update { repository.upsertResult(tournament.id, entry) }
                }

            tx.get { repository.getResults(tournament.id) } shouldContainExactly upserted.sortedWith(RESULT_ORDER)
        },
        ContractCase("getResultsByTournaments groups by tournament id as Postgres orders uuid") {
            val seasonId = seeds.season()
            val winner = NewTournamentResult(seeds.golfer(), position = 1)
            val events = (1..4).map { tx.update { repository.create(masters(seasonId).copy(pgaTournamentId = null)) } }
            val asked = events.take(3).map { event -> tx.update { repository.upsertResult(event.id, winner) } }
            tx.update { repository.upsertResult(events.last().id, winner) }

            tx.get { repository.getResultsByTournaments(asked.map { it.tournamentId }) } shouldContainExactly
                asked.sortedWith(compareBy(POSTGRES_UUID_ORDER) { it.tournamentId.value })
            tx.get { repository.getResultsByTournaments(emptyList()) }.shouldBeEmpty()
        },
        ContractCase("findResultsForGolfer counts a tie across the tournament's whole field, not the golfer's rows") {
            val seasonId = seeds.season()
            val (target, rival, winner) = listOf(seeds.golfer(), seeds.golfer(), seeds.golfer())
            val unlinked = masters(seasonId).copy(pgaTournamentId = null)
            val tied = tx.update { repository.create(unlinked) }
            val alone = tx.update { repository.create(unlinked) }
            val outside = tx.update { repository.create(unlinked) }
            val unplaced = tx.update { repository.create(unlinked) }
            val unasked = tx.update { repository.create(unlinked) }
            tx.update {
                fun finish(
                    event: Tournament,
                    golfer: GolferId,
                    position: Int?,
                ) = repository.upsertResult(event.id, NewTournamentResult(golfer, position))
                finish(tied, winner, position = 1)
                finish(tied, target, position = 3)
                finish(tied, rival, position = 3)
                finish(alone, target, position = 10)
                finish(alone, rival, position = 3)
                finish(outside, target, position = 11)
                finish(unplaced, target, position = null)
                finish(unasked, target, position = 1)
            }
            val asked = listOf(tied, alone, outside, unplaced).map { it.id }

            val finishes = tx.get { repository.findResultsForGolfer(target, asked, positionAtMost = 10) }

            val tiedAtThree = GolferFinish(tied.id, position = 3, numTied = 2)
            val tenthAlone = GolferFinish(alone.id, position = 10, numTied = 1)
            finishes shouldContainExactly
                listOf(tiedAtThree, tenthAlone).sortedWith(compareBy(POSTGRES_UUID_ORDER) { it.tournamentId.value })
            tx.get { repository.findResultsForGolfer(target, emptyList(), positionAtMost = 10) }.shouldBeEmpty()
        },
        ContractCase("deleting results by tournament or by season removes and counts only theirs") {
            val seasonId = seeds.season()
            val otherSeason = seeds.season()
            val golfers = listOf(seeds.golfer(), seeds.golfer())
            val first = tx.update { repository.create(masters(seasonId)) }
            val second = tx.update { repository.create(masters(seasonId).copy(pgaTournamentId = null)) }
            val elsewhere = tx.update { repository.create(masters(otherSeason).copy(pgaTournamentId = null)) }
            tx.update {
                listOf(first, second, elsewhere).forEach { event ->
                    golfers.forEach { golfer ->
                        repository.upsertResult(event.id, NewTournamentResult(golfer))
                    }
                }
            }

            tx.update { repository.deleteResultsByTournament(first.id) } shouldBe 2
            tx.update { repository.deleteResultsBySeason(seasonId) } shouldBe 2

            tx.get { repository.getResultsByTournaments(listOf(first.id, second.id)) }.shouldBeEmpty()
            tx.get { repository.getResults(elsewhere.id) }.map { it.golferId } shouldContainExactlyInAnyOrder golfers
        },
    )
