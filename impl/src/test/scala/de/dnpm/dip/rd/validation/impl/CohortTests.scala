package de.dnpm.dip.rd.validation.impl


import scala.util.Random
import cats.data.{
  NonEmptyList,
  ValidatedNel
}
import org.scalatest.flatspec.AsyncFlatSpec
import org.scalatest.matchers.must.Matchers._
import de.ekut.tbi.generators.Gen
import de.dnpm.dip.coding.Coding
import de.dnpm.dip.rd.model.{
  Cohort,
  CohortMembership,
  RDPatientRecord
}
import de.dnpm.dip.service.DataUpload
import de.dnpm.dip.service.validation.Issue
import de.dnpm.dip.service.validation.ValidationService.{
  Validate,
  FatalIssuesDetected,
  UnacceptableIssuesDetected
}
import de.dnpm.dip.rd.validation.api.RDValidationService
import de.dnpm.dip.rd.gens.Generators._
import Issue.Severity


class CohortTests extends AsyncFlatSpec
{

  implicit val rnd: Random =
    new Random

  private val cohortNode = "Kohorten-Zugehörigkeit"

  private val phenopacketStore = Coding[Cohort]("phenopacket-store-2025","GA4GH Phenopacket Store (Danis et al. 2025)")
  private val lirical          = Coding[Cohort]("lirical-robinson-2020","LIRICAL benchmark (Robinson et al. 2020)")
  private val scn2a            = Coding[Cohort]("scn2a-crawford-2021","SCN2A cohort (Crawford et al. 2021)")


  private def issuesOf[T](result: ValidatedNel[Issue,T]): List[Issue] =
    result.fold(_.toList, _ => Nil)

  private def validate(membership: CohortMembership): List[Issue] =
    issuesOf(RDValidators.cohortMembershipValidator(membership))

  private def cohortIssues(record: RDPatientRecord): List[Issue] =
    issuesOf(RDValidators.patientRecordValidator(record))
      .filter(_.path.nodes.headOption.contains(cohortNode))

  private def record: RDPatientRecord =
    Gen.of[RDPatientRecord].next


  "A consistent cohort membership" must "raise no issue" in {

    validate(CohortMembership(phenopacketStore,NonEmptyList.of(phenopacketStore,lirical))) mustBe empty

    validate(CohortMembership(scn2a,NonEmptyList.one(scn2a))) mustBe empty
  }


  it must "match the source cohort by code, not by display" in {

    validate(
      CohortMembership(phenopacketStore.copy(display = None),NonEmptyList.of(lirical,phenopacketStore))
    ) mustBe empty
  }


  "A source cohort missing from the memberships" must "raise an Error" in {

    val issues =
      validate(CohortMembership(scn2a,NonEmptyList.of(phenopacketStore,lirical)))

    issues must have size 1
    issues.head.severity mustBe Severity.Error
    issues.head.path.nodes mustBe List(cohortNode,"Quell-Kohorte")
    issues.head.message must include (scn2a.code.value)
  }


  "Duplicate cohort codes" must "raise a Warning, not an Error" in {

    val issues =
      validate(CohortMembership(phenopacketStore,NonEmptyList.of(phenopacketStore,lirical,phenopacketStore.copy(display = None))))

    issues must have size 1
    issues.head.severity mustBe Severity.Warning
    issues.head.path.nodes mustBe List(cohortNode,"Kohorten")
    issues.head.message must include (phenopacketStore.code.value)
  }


  "Non-slug cohort codes" must "raise a Warning, not an Error" in {

    val invalidCodes =
      List("Phenopacket-Store-2025","pp_store","pp store","pp--store","-pp","pp-","pp,store","pp|store","pp+store","")

    all (
      invalidCodes.map {
        code =>
          val cohort = Coding[Cohort](code)
          validate(CohortMembership(cohort,NonEmptyList.of(cohort,lirical)))
      }
    ) must matchPattern {
      case List(Issue(Severity.Warning,_,Issue.Path(List(`cohortNode`,"Kohorten")))) =>
    }
  }


  it must "be accepted when they are slugs" in {

    all (
      List("phenopacket-store-2025","lirical2020","a","0-1-x").map {
        code =>
          val cohort = Coding[Cohort](code)
          validate(CohortMembership(cohort,NonEmptyList.one(cohort)))
      }
    ) mustBe empty
  }


  "Generated RDPatientRecords" must "carry cohorts and validate without cohort issues" in {

    val records = List.fill(30)(record)

    all (records.map(_.cohorts)) must be (defined)
    all (records.map(cohortIssues)) mustBe empty
  }


  "An RDPatientRecord without cohorts" must "raise no cohort issue (in particular no Error or Warning)" in {

    val issues = cohortIssues(record.copy(cohorts = None))

    issues.filter(_.severity >= Severity.Warning) mustBe empty
    issues mustBe empty
  }


  "An RDPatientRecord whose source cohort is missing from the memberships" must "be rejected" in {

    val invalid =
      record.copy(cohorts = Some(CohortMembership(scn2a,NonEmptyList.of(phenopacketStore,lirical))))

    cohortIssues(invalid).map(i => i.severity -> i.path.nodes) mustBe List(Severity.Error -> List(cohortNode,"Quell-Kohorte"))

    // The service rejects the upload (HTTP 422 at the gateway), whatever else the random record contains
    (RDValidationService.getInstance.get ! Validate(DataUpload(invalid,None),false)).map {

      case Left(UnacceptableIssuesDetected(report)) =>
        report.issues.toList.map(_.path.nodes) must contain (List(cohortNode,"Quell-Kohorte"))

      case Left(FatalIssuesDetected(report)) =>
        report.issues.toList.map(_.path.nodes) must contain (List(cohortNode,"Quell-Kohorte"))

      case other => fail(s"Expected the upload to be rejected, got $other")
    }
  }

}
