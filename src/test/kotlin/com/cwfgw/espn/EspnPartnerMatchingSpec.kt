package com.cwfgw.espn

import com.cwfgw.db.Transactor
import com.cwfgw.golfers.CreateGolferRequest
import com.cwfgw.golfers.Golfer
import com.cwfgw.golfers.GolferId
import com.cwfgw.golfers.GolferRepository
import com.cwfgw.testing.RecordedZurich
import com.cwfgw.testing.ZURICH_DATE
import com.cwfgw.testing.ZURICH_ESPN_ID
import com.cwfgw.testing.ZURICH_TEAM_COUNT
import com.cwfgw.testing.orFail
import com.cwfgw.testing.postgresHarness
import com.cwfgw.testing.rosterPath
import com.cwfgw.testing.seedTournament
import com.cwfgw.testing.testEspnService
import com.cwfgw.tournamentLinks.TournamentLinkRepository
import com.cwfgw.tournaments.Tournament
import com.cwfgw.tournaments.TournamentRepository
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode

private const val MATT_FITZPATRICK = "9037"
private const val ALEX_FITZPATRICK = "4364865"
private const val FITZPATRICKS = "team:132535"
private const val TOM_KIM = "4602673"
private const val TOM_KIM_SLOT = "team:132528:1"

/** Real Postgres, because a surname-only golfer is a row the import inserts and the unique ESPN id is a constraint. */
class EspnPartnerMatchingSpec : FunSpec({

    val postgres = postgresHarness()
    val tx = Transactor(postgres.dsl, postgres.maxPoolSize)
    val golfers = GolferRepository()
    val tournaments = TournamentRepository()
    val links = TournamentLinkRepository()

    fun serviceOver(zurich: RecordedZurich): EspnService =
        testEspnService(
            client = zurich.client,
            golferRepository = golfers,
            tournamentRepository = tournaments,
            linkRepository = links,
            tx = tx,
        )

    suspend fun seededZurich(): Tournament =
        tx.update { checkNotNull(tournaments.findById(seedTournament(ZURICH_ESPN_ID))) }

    suspend fun golfer(
        firstName: String,
        lastName: String,
        espnId: String? = null,
    ): Golfer =
        tx.update {
            golfers.create(CreateGolferRequest(pgaPlayerId = espnId, firstName = firstName, lastName = lastName))
        }

    suspend fun import(
        zurich: RecordedZurich,
        tournament: Tournament,
    ): EspnImportWarnings {
        val service = serviceOver(zurich)
        val event = service.fetchEspnEvents(tournament.startDate).orFail().single()
        return tx.update { service.persistImportIn(tournament, event) }.single()
    }

    suspend fun creditedGolfers(tournament: Tournament): List<Pair<String?, Golfer>> =
        tx.read {
            val byId = golfers.findAll(search = null).associateBy { it.id }
            tournaments.getResults(tournament.id).map { it.pairKey to byId.getValue(it.golferId) }
        }

    suspend fun previewedGolfers(
        zurich: RecordedZurich,
        tournament: Tournament,
    ): List<Pair<String?, GolferId>> {
        val service = serviceOver(zurich)
        val context = tx.read { service.loadLivePreviewContextIn(tournament.seasonId, listOf(tournament)) }
        return service.previewForTournament(context, tournament).orFail()
            .leaderboard.mapNotNull { row -> row.golferId?.let { row.pairKey to it } }
    }

    test("an import credits every partner of the recorded field to the golfer holding its athlete's id") {
        val zurich = RecordedZurich()
        val tournament = seededZurich()
        zurich.athletesByPairKey.values.flatten().forEach { athlete ->
            // Named apart from ESPN, so only the id can match them.
            golfer(firstName = "Golfer", lastName = "Number${athlete.espnId}", espnId = athlete.espnId)
        }

        val warnings = import(zurich, tournament)

        val credited = creditedGolfers(tournament)
        credited shouldHaveSize 2 * ZURICH_TEAM_COUNT
        credited.groupBy({ it.first }, { it.second.pgaPlayerId }).mapValues { (_, ids) -> ids.toSet() } shouldBe
            zurich.athletesByPairKey.mapValues { (_, athletes) -> athletes.map { it.espnId }.toSet() }
        warnings.createdGolfers.shouldBeEmpty()
        warnings.surnameMatchedPartners.shouldBeEmpty()
    }

    test("an import into an empty golfer table creates full-named golfers with ids, never a surname alone") {
        val zurich = RecordedZurich()
        val tournament = seededZurich()

        import(zurich, tournament)

        val created = creditedGolfers(tournament).map { (_, golfer) -> golfer }
        created shouldHaveSize 2 * ZURICH_TEAM_COUNT
        created.filter { it.firstName.isBlank() || it.pgaPlayerId == null }.shouldBeEmpty()
    }

    test("a partner with no golfer under its id takes the id-less golfer of its full name, not a surname twin") {
        val tournament = seededZurich()
        val alex = golfer("Alex", "Fitzpatrick")
        val matt = golfer("Matt", "Fitzpatrick", espnId = MATT_FITZPATRICK)

        import(RecordedZurich(), tournament)

        val fitzpatricks =
            creditedGolfers(tournament).map { (_, golfer) -> golfer }.filter { it.lastName == "Fitzpatrick" }
        fitzpatricks.map { it.id } shouldContainExactlyInAnyOrder listOf(alex.id, matt.id)
        fitzpatricks.filter { it.pgaPlayerId == null }.shouldBeEmpty()
    }

    listOf("answers" to RecordedZurich(), "is down" to coreApiDown()).forEach { (state, zurich) ->
        test("a manual link on a partner's slot outranks every match when the core API $state") {
            val tournament = seededZurich()
            val linked = golfer("Joohyung", "Kim")
            golfer("Tom", "Kim", espnId = TOM_KIM)
            tx.update { links.upsert(tournament.id, TOM_KIM_SLOT, linked.id) }

            val listing = serviceOver(zurich).listCompetitorsForLinking(tournament.id).orFail()
            import(zurich, tournament)

            val row = listing.competitors.single { it.espnCompetitorId == TOM_KIM_SLOT }
            row.hasOverride shouldBe true
            row.linkedGolfer?.id shouldBe linked.id
            creditedGolfers(tournament).filter { (pairKey, _) -> pairKey == "team:132528" }
                .map { (_, golfer) -> golfer.id }.contains(linked.id) shouldBe true
        }
    }

    listOf("$FITZPATRICKS:0", "$FITZPATRICKS:1").forEach { slot ->
        listOf(MATT_FITZPATRICK, ALEX_FITZPATRICK).forEach { linkedId ->
            test("a link from $slot to athlete $linkedId leaves the brother his own result") {
                val tournament = seededZurich()
                val brothers =
                    listOf(
                        golfer("Matt", "Fitzpatrick", espnId = MATT_FITZPATRICK),
                        golfer("Alex", "Fitzpatrick", espnId = ALEX_FITZPATRICK),
                    )
                val linked = brothers.single { it.pgaPlayerId == linkedId }
                tx.update { links.upsert(tournament.id, slot, linked.id) }
                val zurich = RecordedZurich()

                val listing = serviceOver(zurich).listCompetitorsForLinking(tournament.id).orFail()
                val previewed = previewedGolfers(zurich, tournament)
                import(zurich, tournament)

                val rows = listing.competitors.filter { it.espnCompetitorId.startsWith(FITZPATRICKS) }
                rows.single { it.espnCompetitorId == slot }.linkedGolfer?.id shouldBe linked.id
                rows.mapNotNull { it.linkedGolfer?.id } shouldContainExactlyInAnyOrder brothers.map { it.id }
                previewed shouldContainExactlyInAnyOrder brothers.map { FITZPATRICKS to it.id }
                creditedGolfers(tournament).filter { (pairKey, _) -> pairKey == FITZPATRICKS }
                    .map { (_, golfer) -> golfer.id } shouldContainExactlyInAnyOrder brothers.map { it.id }
            }
        }
    }

    test("a link to a golfer ESPN names differently stays on the partner it was made for") {
        val tournament = seededZurich()
        val matthew = golfer("Matthew", "Fitzpatrick")
        tx.update { links.upsert(tournament.id, "$FITZPATRICKS:0", matthew.id) }
        val zurich = RecordedZurich()

        val listing = serviceOver(zurich).listCompetitorsForLinking(tournament.id).orFail()
        import(zurich, tournament)

        val linked = listing.competitors.single { it.espnCompetitorId == "$FITZPATRICKS:0" }
        linked.name shouldBe "Matt Fitzpatrick"
        linked.linkedGolfer?.id shouldBe matthew.id
        val fitzpatricks = creditedGolfers(tournament).filter { it.first == FITZPATRICKS }.map { it.second }
        fitzpatricks.map { it.firstName to it.pgaPlayerId } shouldContainExactlyInAnyOrder
            listOf("Matthew" to null, "Alex" to ALEX_FITZPATRICK)
    }

    test("a team that fell back to surnames never takes a golfer ESPN identified on another team") {
        val zurich = RecordedZurich()
        zurich.fault = { path ->
            if (path == rosterPath("132543")) respondError(HttpStatusCode.ServiceUnavailable) else null
        }
        val tournament = seededZurich()
        val tomKim = golfer("Tom", "Kim", espnId = TOM_KIM)

        val previewed = previewedGolfers(zurich, tournament)
        val warnings = import(zurich, tournament)

        previewed shouldBe listOf("team:132528" to tomKim.id)
        creditedGolfers(tournament).filter { (_, golfer) -> golfer.id == tomKim.id }
            .map { (pairKey, _) -> pairKey } shouldBe listOf("team:132528")
        warnings.surnameMatchedPartners shouldBe listOf("Palmer", "Kim")
    }

    test("a contested partner is reported under the id its link is stored by") {
        val zurich = RecordedZurich()
        val tournament = seededZurich()
        golfer("Danny", "Brown")

        val contested = import(zurich, tournament).contestedCompetitors

        contested.map { it.name } shouldContainExactlyInAnyOrder listOf("Daniel Brown", "Blades Brown")
        contested.map { it.espnCompetitorId } shouldContainExactlyInAnyOrder
            zurich.fetch().competitors.filter { it.name in setOf("Daniel Brown", "Blades Brown") }
                .map { it.overrideKey }
    }

    test("with the core API down, an import still writes results by surname and warns of each partner") {
        val tournament = seededZurich()
        val parry = golfer("John", "Parry", espnId = "1")
        val linked = golfer("Joohyung", "Kim")
        tx.update { links.upsert(tournament.id, TOM_KIM_SLOT, linked.id) }

        val warnings = import(coreApiDown(), tournament)

        creditedGolfers(tournament).filter { (_, golfer) -> golfer.id == parry.id }
            .map { (pairKey, _) -> pairKey } shouldBe listOf("team:132547")
        // Every partner but the one an admin linked, which no surname decided.
        warnings.surnameMatchedPartners shouldHaveSize 2 * ZURICH_TEAM_COUNT - 1
        tx.read { tournaments.findById(tournament.id) }?.isTeamEvent shouldBe true
    }

    test("the roster athlete pool offers identified partners and leaves surname-only ones out") {
        val calendar = listOf(EspnCalendarEntry(ZURICH_ESPN_ID, "Zurich Classic", "2026-04-23T04:00Z"))
        val identified = RecordedZurich()

        suspend fun poolOf(zurich: RecordedZurich): List<EspnAthlete> {
            val scoreboard = mapOf(ZURICH_DATE to listOf(zurich.fetch()))
            return testEspnService(FakeEspnClient(tournamentsByDate = scoreboard, calendar = calendar))
                .fetchActivePlayers()
        }

        poolOf(identified) shouldContainExactlyInAnyOrder identified.athletesByPairKey.values.flatten()
        poolOf(coreApiDown()).shouldBeEmpty()
    }
})

private fun coreApiDown(): RecordedZurich =
    RecordedZurich(fault = { respondError(HttpStatusCode.ServiceUnavailable) })
