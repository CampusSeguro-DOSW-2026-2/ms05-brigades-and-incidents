package edu.eci.dosw.brigades_and_incidents.service;

import edu.eci.dosw.brigades_and_incidents.client.UbicacionClient;
import edu.eci.dosw.brigades_and_incidents.client.UsuarioClient;
import edu.eci.dosw.brigades_and_incidents.dto.CrearIncidenteRequest;
import edu.eci.dosw.brigades_and_incidents.dto.IncidenteResponse;
import edu.eci.dosw.brigades_and_incidents.entity.ConfiguracionOperacionEvento;
import edu.eci.dosw.brigades_and_incidents.entity.EstadoIncidente;
import edu.eci.dosw.brigades_and_incidents.entity.Incidente;
import edu.eci.dosw.brigades_and_incidents.entity.PrioridadIncidente;
import edu.eci.dosw.brigades_and_incidents.entity.TipoUbicacion;
import edu.eci.dosw.brigades_and_incidents.event.IncidenteAuditPublisher;
import edu.eci.dosw.brigades_and_incidents.mapper.IncidenteMapper;
import edu.eci.dosw.brigades_and_incidents.repository.AsignacionBrigadistaRepository;
import edu.eci.dosw.brigades_and_incidents.repository.BrigadistaRepository;
import edu.eci.dosw.brigades_and_incidents.repository.EstadoIncidenteRepository;
import edu.eci.dosw.brigades_and_incidents.repository.HistorialIncidenteRepository;
import edu.eci.dosw.brigades_and_incidents.repository.IncidenteRepository;
import edu.eci.dosw.brigades_and_incidents.repository.PrioridadIncidenteRepository;
import edu.eci.dosw.brigades_and_incidents.repository.TipoUbicacionRepository;
import edu.eci.dosw.brigades_and_incidents.support.PermisosPrueba;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * RF-BEI-04: MS04 crea la solicitud de asistencia con {@code POST /api/v1/incidentes/eventos/{eventoId}} y, cuando su
 * cliente HTTP corta por timeout, el reenvío periódico repite el mismo envío. La cabecera {@code Idempotency-Key}
 * hace que MS05 devuelva el incidente ya creado en vez de duplicarlo; sin la cabecera el registro sigue igual.
 */
class IncidenteIdempotenciaTest {

    private static final String EVENTO_ID = "EVENTO-001";
    private static final String OTRO_EVENTO_ID = "EVENTO-002";
    private static final String USUARIO_ID = "11111111-1111-1111-1111-111111111111";
    private static final String OTRO_USUARIO_ID = "33333333-3333-3333-3333-333333333333";
    private static final String LLAVE = "0b6f6a7e-6f1b-4a0c-9c1e-2f5d8a1b7c30";

    private IncidenteRepository incidenteRepository;
    private HistorialIncidenteRepository historialRepository;
    private PrioridadIncidenteRepository prioridadRepository;
    private EstadoIncidenteRepository estadoRepository;
    private TipoUbicacionRepository tipoUbicacionRepository;
    private AsignacionBrigadistaRepository asignacionRepository;
    private BrigadistaRepository brigadistaRepository;
    private GestionOperacionEventoService gestionEventoService;
    private UbicacionClient ubicacionClient;
    private UsuarioClient usuarioClient;
    private IncidenteMapper incidenteMapper;
    private IncidenteAuditPublisher auditPublisher;

    private IncidenteService incidenteService;

    private TipoUbicacion tipoUbicacion;
    private PrioridadIncidente prioridad;
    private EstadoIncidente estadoReportado;

    @AfterEach
    void limpiarSeguridad() {
        PermisosPrueba.limpiar();
    }

    @BeforeEach
    void setUp() {

        incidenteRepository = mock(IncidenteRepository.class);
        historialRepository = mock(HistorialIncidenteRepository.class);
        prioridadRepository = mock(PrioridadIncidenteRepository.class);
        estadoRepository = mock(EstadoIncidenteRepository.class);
        tipoUbicacionRepository = mock(TipoUbicacionRepository.class);
        asignacionRepository = mock(AsignacionBrigadistaRepository.class);
        brigadistaRepository = mock(BrigadistaRepository.class);
        gestionEventoService = mock(GestionOperacionEventoService.class);
        ubicacionClient = mock(UbicacionClient.class);
        usuarioClient = mock(UsuarioClient.class);
        incidenteMapper = mock(IncidenteMapper.class);
        auditPublisher = mock(IncidenteAuditPublisher.class);

        incidenteService = new IncidenteService(
                incidenteRepository,
                historialRepository,
                prioridadRepository,
                estadoRepository,
                tipoUbicacionRepository,
                asignacionRepository,
                brigadistaRepository,
                gestionEventoService,
                ubicacionClient,
                usuarioClient,
                incidenteMapper,
                auditPublisher
        );

        ConfiguracionOperacionEvento configuracionActiva = mock(ConfiguracionOperacionEvento.class);
        when(configuracionActiva.isPanelHabilitado()).thenReturn(true);
        when(gestionEventoService.obtenerConfiguracion(EVENTO_ID))
                .thenReturn(configuracionActiva);

        tipoUbicacion = mock(TipoUbicacion.class);
        prioridad = mock(PrioridadIncidente.class);
        estadoReportado = mock(EstadoIncidente.class);

        when(tipoUbicacionRepository.findByNombre("EDIFICIO"))
                .thenReturn(Optional.of(tipoUbicacion));
        when(prioridadRepository.findById(1L))
                .thenReturn(Optional.of(prioridad));
        when(estadoRepository.findByNombre("REPORTADO"))
                .thenReturn(Optional.of(estadoReportado));

        when(ubicacionClient.consultarUbicacion("EDIF-001", "EDIFICIO"))
                .thenReturn(new UbicacionClient.UbicacionExterna("EDIF-001", "Edificio principal", "EDIFICIO", true));

        when(asignacionRepository.findByEventoIdAndEstado_Nombre(EVENTO_ID, "VIGENTE"))
                .thenReturn(List.of());

        when(incidenteRepository.save(any(Incidente.class)))
                .thenAnswer(invocation -> {
                    Incidente incidente = invocation.getArgument(0);
                    incidente.setId(UUID.randomUUID());
                    return incidente;
                });
    }

    @Test
    void conLaMismaLlaveDevuelveElIncidenteExistenteSinConsultarMs01NiCrearOtro() {

        PermisosPrueba.autenticarComo("ESTUDIANTE");

        Incidente existente = incidenteExistente(EVENTO_ID, USUARIO_ID);
        when(incidenteRepository.findByIdempotencyKey(LLAVE)).thenReturn(Optional.of(existente));

        IncidenteResponse respuestaEsperada = mock(IncidenteResponse.class);
        when(incidenteMapper.toResponse(existente)).thenReturn(respuestaEsperada);

        IncidenteResponse respuesta = incidenteService.registrarIncidente(EVENTO_ID, requestPropio(), USUARIO_ID, LLAVE);

        assertSame(respuestaEsperada, respuesta);
        verify(incidenteRepository, never()).save(any(Incidente.class));
        verifyNoInteractions(usuarioClient, ubicacionClient, historialRepository, auditPublisher);
    }

    @Test
    void guardaLaLlaveDeIdempotenciaCuandoCreaElIncidente() {

        PermisosPrueba.autenticarComo("ESTUDIANTE");
        autenticarUsuarioGeneral();
        when(incidenteMapper.toResponse(any(Incidente.class))).thenReturn(mock(IncidenteResponse.class));

        incidenteService.registrarIncidente(EVENTO_ID, requestPropio(), USUARIO_ID, LLAVE);

        Incidente guardado = capturarIncidenteGuardado();
        assertEquals(LLAVE, guardado.getIdempotencyKey());
    }

    @Test
    void noDevuelveUnIncidenteDeOtroUsuarioAunqueLaLlaveCoincida() {

        PermisosPrueba.autenticarComo("ESTUDIANTE");

        Incidente deOtro = incidenteExistente(EVENTO_ID, OTRO_USUARIO_ID);
        when(incidenteRepository.findByIdempotencyKey(LLAVE)).thenReturn(Optional.of(deOtro));

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () ->
                incidenteService.registrarIncidente(EVENTO_ID, requestPropio(), USUARIO_ID, LLAVE));

        assertEquals(409, error.getStatusCode().value());
        verify(incidenteRepository, never()).save(any(Incidente.class));
    }

    @Test
    void noDevuelveUnIncidenteDeOtroEventoAunqueLaLlaveCoincida() {

        PermisosPrueba.autenticarComo("ESTUDIANTE");

        Incidente deOtroEvento = incidenteExistente(OTRO_EVENTO_ID, USUARIO_ID);
        when(incidenteRepository.findByIdempotencyKey(LLAVE)).thenReturn(Optional.of(deOtroEvento));

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () ->
                incidenteService.registrarIncidente(EVENTO_ID, requestPropio(), USUARIO_ID, LLAVE));

        assertEquals(409, error.getStatusCode().value());
        verify(incidenteRepository, never()).save(any(Incidente.class));
    }

    @Test
    void unaLlaveEnBlancoSeIgnoraYSeCreaElIncidente() {

        PermisosPrueba.autenticarComo("ESTUDIANTE");
        autenticarUsuarioGeneral();
        when(incidenteMapper.toResponse(any(Incidente.class))).thenReturn(mock(IncidenteResponse.class));

        incidenteService.registrarIncidente(EVENTO_ID, requestPropio(), USUARIO_ID, "   ");

        Incidente guardado = capturarIncidenteGuardado();
        assertNull(guardado.getIdempotencyKey());
        verify(incidenteRepository, never()).findByIdempotencyKey(anyString());
    }

    @Test
    void rechazaUnaLlaveDeMasDe100Caracteres() {

        PermisosPrueba.autenticarComo("ESTUDIANTE");

        String larga = "x".repeat(101);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () ->
                incidenteService.registrarIncidente(EVENTO_ID, requestPropio(), USUARIO_ID, larga));

        assertEquals("La llave de idempotencia no puede superar 100 caracteres.", error.getMessage());
        verify(incidenteRepository, never()).findByIdempotencyKey(anyString());
        verify(incidenteRepository, never()).save(any(Incidente.class));
    }

    @Test
    void sinLlaveNoConsultaPorLlaveYSeComportaComoAntes() {

        PermisosPrueba.autenticarComo("ESTUDIANTE");
        autenticarUsuarioGeneral();
        when(incidenteMapper.toResponse(any(Incidente.class))).thenReturn(mock(IncidenteResponse.class));

        incidenteService.registrarIncidente(EVENTO_ID, requestPropio(), USUARIO_ID);

        verify(incidenteRepository, never()).findByIdempotencyKey(anyString());
        verify(auditPublisher).publicar(
                anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        assertNull(capturarIncidenteGuardado().getIdempotencyKey());
    }

    private void autenticarUsuarioGeneral() {
        when(usuarioClient.consultarUsuario(USUARIO_ID)).thenReturn(new UsuarioClient.UsuarioExterno(
                USUARIO_ID, "Daniel García", List.of("ESTUDIANTE"), "ACTIVO"));
    }

    private Incidente incidenteExistente(String eventoId, String reportanteId) {
        Incidente incidente = new Incidente();
        incidente.setId(UUID.randomUUID());
        incidente.setEventoId(eventoId);
        incidente.setReportanteId(reportanteId);
        incidente.setTipoUbicacion(tipoUbicacion);
        incidente.setPrioridad(prioridad);
        incidente.setEstado(estadoReportado);
        return incidente;
    }

    private CrearIncidenteRequest requestPropio() {
        return new CrearIncidenteRequest(null, 1L, "EDIF-001", "EDIFICIO", "Solicitud de ayuda.");
    }

    private Incidente capturarIncidenteGuardado() {
        org.mockito.ArgumentCaptor<Incidente> captor = org.mockito.ArgumentCaptor.forClass(Incidente.class);
        verify(incidenteRepository).save(captor.capture());
        return captor.getValue();
    }
}
