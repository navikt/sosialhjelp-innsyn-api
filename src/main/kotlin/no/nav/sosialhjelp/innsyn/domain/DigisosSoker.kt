package no.nav.sosialhjelp.innsyn.domain

import no.nav.sosialhjelp.innsyn.digisossak.hendelser.HendelseDto
import java.time.LocalDateTime

data class Hendelse(
    val hendelseType: HendelseTekstType,
    val tidspunkt: LocalDateTime,
    val url: UrlResponse? = null,
    val type: HistorikkType? = null,
    val tekstArgument: String? = null,
    val saksReferanse: String? = null,
    val utbetalingsStatus: UtbetalingsStatus? = null,
)

data class UrlResponse(
    val linkTekst: HendelseTekstType,
    val link: String,
)

data class ForelopigSvar(
    val harMottattForelopigSvar: Boolean,
    val link: String?,
    val timestamp: LocalDateTime? = null,
)

enum class SoknadsStatus {
    SENDT,
    MOTTATT,
    UNDER_BEHANDLING,
    FERDIGBEHANDLET,
    BEHANDLES_IKKE,
}

enum class SaksStatus {
    UNDER_BEHANDLING,
    IKKE_INNSYN,
    FERDIGBEHANDLET,
    BEHANDLES_IKKE,
    FEILREGISTRERT,
}

enum class UtbetalingsStatus {
    PLANLAGT_UTBETALING,
    UTBETALT,
    STOPPET,
    ANNULLERT,
}

enum class UtfallVedtak {
    INNVILGET,
    DELVIS_INNVILGET,
    AVSLATT,
    AVVIST,
}

enum class Oppgavestatus {
    RELEVANT,
    ANNULLERT,

    // OPPFYLT og IKKE_OPPFYLT er ugyldiggjort som statuser på vilkår.
    OPPFYLT,
    IKKE_OPPFYLT,
    LEVERT_TIDLIGERE,
}

enum class HistorikkType {
    TILDELT_NAV_KONTOR,
    DOKUMENTASJONSKRAV,
}

interface HendelseDtoMapper {
    fun mapTilHendelseDto(
        hendelse: Hendelse,
        enhetNavn: String?,
    ): HendelseDto?
}

enum class HendelseTekstType : HendelseDtoMapper {
    SOKNAD_SEND_TIL_KONTOR {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.Sendt(hendelse.tidspunkt, hendelse.tekstArgument, hendelse.url?.link)
    },
    SOKNAD_UNDER_BEHANDLING {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.SoknadUnderBehandling(hendelse.tidspunkt, enhetNavn)
    },
    SOKNAD_MOTTATT_MED_KOMMUNENAVN {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.Mottatt(hendelse.tidspunkt, hendelse.tekstArgument)
    },
    SOKNAD_MOTTATT_UTEN_KOMMUNENAVN {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.Mottatt(hendelse.tidspunkt, enhetNavn)
    },
    SOKNAD_FERDIGBEHANDLET {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.SoknadFerdigBehandlet(hendelse.tidspunkt, hendelse.url?.link)
    },
    SOKNAD_BEHANDLES_IKKE {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.BehandlesIkke(hendelse.tidspunkt)
    },
    SOKNAD_VIDERESENDT_PAPIRSOKNAD_MED_NORG_ENHET {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.Videresendt(hendelse.tidspunkt, hendelse.tekstArgument, true)
    },
    SOKNAD_VIDERESENDT_PAPIRSOKNAD_UTEN_NORG_ENHET {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.Videresendt(hendelse.tidspunkt, hendelse.tekstArgument, true)
    },
    SOKNAD_VIDERESENDT_MED_NORG_ENHET {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.Videresendt(hendelse.tidspunkt, hendelse.tekstArgument, false)
    },
    SOKNAD_VIDERESENDT_UTEN_NORG_ENHET {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.Videresendt(hendelse.tidspunkt, hendelse.tekstArgument, false)
    },
    SOKNAD_KAN_IKKE_VISE_STATUS_MED_TITTEL {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.SoknadKanIkkeViseStatus(hendelse.tidspunkt, hendelse.tekstArgument)
    },
    SOKNAD_KAN_IKKE_VISE_STATUS_UTEN_TITTEL {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.SoknadKanIkkeViseStatus(hendelse.tidspunkt, hendelse.tekstArgument)
    },
    SAK_UNDER_BEHANDLING_MED_TITTEL {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.SakUnderBehandling(hendelse.tidspunkt, hendelse.tekstArgument)
    },
    SAK_UNDER_BEHANDLING_UTEN_TITTEL {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.SakUnderBehandling(hendelse.tidspunkt, hendelse.tekstArgument)
    },
    SAK_FERDIGBEHANDLET_MED_TITTEL {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.SakFerdigBehandlet(hendelse.tidspunkt, hendelse.tekstArgument, hendelse.url?.link)
    },
    SAK_FERDIGBEHANDLET_UTEN_TITTEL {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.SakFerdigBehandlet(hendelse.tidspunkt, hendelse.tekstArgument, hendelse.url?.link)
    },
    SAK_KAN_IKKE_VISE_STATUS_MED_TITTEL {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.SakKanIkkeViseStatus(hendelse.tidspunkt, hendelse.tekstArgument)
    },
    SAK_KAN_IKKE_VISE_STATUS_UTEN_TITTEL {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.SakKanIkkeViseStatus(hendelse.tidspunkt, hendelse.tekstArgument)
    },
    ANTALL_SENDTE_VEDLEGG {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto =
            HendelseDto.LevertEtterspurtDokumentasjon(
                hendelse.tidspunkt,
                hendelse.tekstArgument?.toIntOrNull() ?: 0,
            )
    },
    UTBETALINGER_OPPDATERT {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto =
            HendelseDto.UtbetalingerOppdatert(
                hendelse.tidspunkt,
                hendelse.utbetalingsStatus ?: UtbetalingsStatus.PLANLAGT_UTBETALING,
            )
    },
    BREV_OM_SAKSBEANDLINGSTID {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.ForelopigSvarHendelse(hendelse.tidspunkt, hendelse.url?.link, enhetNavn)
    },
    ETTERSPOR_MER_DOKUMENTASJON {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.EtterspurtDokumentasjon(hendelse.tidspunkt, hendelse.url?.link, enhetNavn)
    },
    ETTERSPOR_IKKE_MER_DOKUMENTASJON {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.LevertEtterspurtDokumentasjon(hendelse.tidspunkt, 0)
    },
    DOKUMENTASJONKRAV {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.DokumentasjonKrav(hendelse.tidspunkt, hendelse.url?.link)
    },
    SOKNAD_SEND_TIL_KONTOR_LENKETEKST {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto? = null
    },
    VIS_BREVET_LENKETEKST {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto? = null
    },
    KLAGE_SENDT {
        override fun mapTilHendelseDto(
            hendelse: Hendelse,
            enhetNavn: String?,
        ): HendelseDto = HendelseDto.KlageSendt(hendelse.tidspunkt)
    },
}
