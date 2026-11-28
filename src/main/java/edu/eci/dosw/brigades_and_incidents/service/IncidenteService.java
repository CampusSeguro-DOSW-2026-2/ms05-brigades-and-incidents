package edu.eci.dosw.brigades_and_incidents.service;

import edu.eci.dosw.brigades_and_incidents.client.UbicacionClient;
import edu.eci.dosw.brigades_and_incidents.client.UsuarioClient;
import edu.eci.dosw.brigades_and_incidents.dto.CrearIncidenteRequest;
import edu.eci.dosw.brigades_and_incidents.dto.EditarIncidenteRequest;
import edu.eci.dosw.brigades_and_incidents.dto.IncidenteResponse;
import edu.eci.dosw.brigades_and_incidents.entity.*;
import edu.eci.dosw.brigades_and_incidents.event.IncidenteAuditPublisher;
import edu.eci.dosw.brigades_and_incidents.exception.Ms01IntegrationException;
import edu.eci.dosw.brigades_and_incidents.mapper.IncidenteMapper;
import edu.eci.dosw.brigades_and_incidents.repository.*;
import edu.eci.dosw.brigades_and_incidents.security.Permisos;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class IncidenteService {


    private final IncidenteRepository incidenteRepository;
    private final HistorialIncidenteRepository historialRepository;
    private final PrioridadIncidenteRepository prioridadRepository;
    private final EstadoIncidenteRepository estadoRepository;
    private final TipoUbicacionRepository tipoUbicacionRepository;
    private final AsignacionBrigadistaRepository asignacionRepository;
    private final BrigadistaRepository brigadistaRepository;
    private final GestionOperacionEventoService gestionEventoService;
    private final UbicacionClient ubicacionClient;
    private final UsuarioClient usuarioClient;
    private final IncidenteMapper incidenteMapper;
    private final IncidenteAuditPublisher auditPublisher;

    public IncidenteService(
            IncidenteRepository incidenteRepository,
            HistorialIncidenteRepository historialRepository,
            PrioridadIncidenteRepository prioridadRepository,
            EstadoIncidenteRepository estadoRepository,
            TipoUbicacionRepository tipoUbicacionRepository,
            AsignacionBrigadistaRepository asignacionRepository,
            BrigadistaRepository brigadistaRepository,
            GestionOperacionEventoService gestionEventoService,
            UbicacionClient ubicacionClient,
            UsuarioClient usuarioClient,
            IncidenteMapper incidenteMapper,
            IncidenteAuditPublisher auditPublisher
    ) {
        this.incidenteRepository = incidenteRepository;
        this.historialRepository = historialRepository;
        this.prioridadRepository = prioridadRepository;
        this.estadoRepository = estadoRepository;
        this.tipoUbicacionRepository = tipoUbicacionRepository;
        this.asignacionRepository = asignacionRepository;
        this.brigadistaRepository = brigadistaRepository;
        this.gestionEventoService = gestionEventoService;
        this.ubicacionClient = ubicacionClient;
        this.usuarioClient = usuarioClient;
        this.incidenteMapper = incidenteMapper;
        this.auditPublisher = auditPublisher;
    }

    @Transactional
    public IncidenteResponse registrarIncidente(
            String eventoId,
            CrearIncidenteRequest request,
            String reportanteId
    ) {
        return registrarIncidente(eventoId, request, reportanteId, null);
    }

    /**
     * Registra un incidente y, si el emisor envía una llave de idempotencia, devuelve el incidente ya creado con esa
     * llave en vez de duplicarlo (RF-BEI-04). MS04 registra la solicitud de asistencia desde el check-in y, cuando su
     * cliente HTTP corta por timeout, el reenvío periódico repite el mismo envío: con la llave el reintento es seguro.
     *
     * @param eventoId evento del incidente
     * @param request datos del incidente
     * @param reportanteId usuario autenticado que reporta
     * @param idempotencyKey llave del emisor; vacía o ausente se ignora
     * @return el incidente creado, o el ya creado con esa llave
     */
    @Transactional
    public IncidenteResponse registrarIncidente(
            String eventoId,
            CrearIncidenteRequest request,
            String reportanteId,
            String idempotencyKey
    ) {
        validarIdentidad(reportanteId);

        String llave = normalizarLlave(idempotencyKey);

        validarPermisosRegistro();

        if (llave != null) {
            var existente = incidenteRepository.findByIdempotencyKey(llave);

            if (existente.isPresent()) {
                return respuestaIdempotente(existente.get(), eventoId, reportanteId);
            }
        }

        UsuarioClient.UsuarioExterno usuario =
                usuarioClient.consultarUsuario(reportanteId);

        validarUsuarioExistenteYActivo(usuario);

        boolean esBrigadista = Permisos.tiene(Permisos.PANEL_VER_PROPIO);

        String nombreAfectado;

        if (esBrigadista && request.nombreAfectado() != null
                && !request.nombreAfectado().isBlank()) {

            validarBrigadistaActivo(reportanteId);
            nombreAfectado = request.nombreAfectado().trim();

        } else {

            nombreAfectado = usuario.nombreCompleto();

            if (nombreAfectado == null || nombreAfectado.isBlank()) {
                throw new Ms01IntegrationException(
                        "MS01 no devolvió el nombre completo del usuario."
                );
            }
        }

        validarEventoActivo(eventoId);

        UbicacionClient.UbicacionExterna ubicacion =
                validarUbicacion(request);

        TipoUbicacion tipoUbicacion = tipoUbicacionRepository
                .findByNombre(request.tipoUbicacion().trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "El tipo de ubicación no está registrado."
                        )
                );

        PrioridadIncidente prioridad = prioridadRepository
                .findById(request.prioridadId())
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "La prioridad seleccionada no existe."
                        )
                );

        // Buscar un brigadista activo y asignado a esta ubicación. La zona se identifica por su id: el tipo no
        // siempre viaja igual entre MS04 y MS05 (PUNTO_ENCUENTRO frente a ZONA_SEGURA), y la consulta de
        // incidentes y la autorización de atención ya comparan solo el identificador.
        String responsableId = seleccionarBrigadistaResponsable(
                eventoId,
                ubicacion.id()
        );

        // El estado inicial depende de si se encontró un responsable.
        EstadoIncidente estado = estadoRepository
                .findByNombre(responsableId != null ? "ASIGNADO" : "REPORTADO")
                .orElseThrow(() ->
                        new IllegalStateException(
                                "No se encuentra el estado inicial del incidente."
                        )
                );

        Incidente incidente = new Incidente();
        incidente.setEventoId(eventoId);
        incidente.setNombreAfectado(nombreAfectado);
        incidente.setReportanteId(reportanteId);
        incidente.setUbicacionId(ubicacion.id());
        incidente.setTipoUbicacion(tipoUbicacion);
        incidente.setPrioridad(prioridad);
        incidente.setEstado(estado);
        incidente.setDescripcion(request.descripcion());
        incidente.setIdempotencyKey(llave);
        incidente.setBrigadistaResponsableId(responsableId);

        Incidente incidenteGuardado =
                incidenteRepository.save(incidente);

        // Registrar el estado inicial en el historial.
        registrarHistorialInicial(
                incidenteGuardado,
                estado,
                responsableId,
                reportanteId
        );

        IncidenteResponse response =
                incidenteMapper.toResponse(incidenteGuardado);

        Map<String, Object> atributosAuditoria = new LinkedHashMap<>();
        if (prioridad.getNombre() != null && !prioridad.getNombre().isBlank()) {
            atributosAuditoria.put("prioridad", prioridad.getNombre());
        }
        String tipoUbicacionAuditoria = tipoUbicacion.getNombre() != null && !tipoUbicacion.getNombre().isBlank()
                ? tipoUbicacion.getNombre()
                : ubicacion.tipo();
        if (tipoUbicacionAuditoria != null && !tipoUbicacionAuditoria.isBlank()) {
            atributosAuditoria.put("ubicacion_tipo", tipoUbicacionAuditoria);
        }
        if (ubicacion.id() != null && !ubicacion.id().isBlank()) {
            atributosAuditoria.put("ubicacion_id", ubicacion.id());
        }

        auditPublisher.publicar(
                "CREAR_INCIDENTE",
                "INCIDENTE",
                incidenteGuardado.getId().toString(),
                eventoId,
                reportanteId,
                "EXITOSO",
                responsableId != null
                        ? "Se registró el incidente y se asignó automáticamente un brigadista responsable."
                        : "Se registró el incidente sin brigadista responsable disponible.",
                atributosAuditoria
        );

        return response;
    }

    /**
     * Normaliza la llave de idempotencia del emisor: vacía se ignora, y una más larga que la columna se rechaza con
     * 400 en vez de fallar al guardar.
     */
    private static String normalizarLlave(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        String llave = idempotencyKey.trim();
        if (llave.length() > 100) {
            throw new IllegalArgumentException(
                    "La llave de idempotencia no puede superar 100 caracteres."
            );
        }
        return llave;
    }

    /**
     * Devuelve el incidente ya creado con la llave de idempotencia. Solo se entrega a quien lo reportó y en su
     * evento: si la llave la usó otra solicitud, responde 409 sin exponer el incidente ajeno.
     */
    private IncidenteResponse respuestaIdempotente(
            Incidente existente,
            String eventoId,
            String reportanteId
    ) {
        if (!Objects.equals(eventoId, existente.getEventoId())
                || !Objects.equals(reportanteId, existente.getReportanteId())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "La llave de idempotencia ya fue usada por otra solicitud."
            );
        }
        return incidenteMapper.toResponse(existente);
    }

    /**
     * Registra el estado con el que se creó el incidente.
     */
    private void registrarHistorialInicial(
            Incidente incidente,
            EstadoIncidente estadoInicial,
            String responsableId,
            String actorId
    ) {
        HistorialIncidente historial = new HistorialIncidente();

        historial.setIncidente(incidente);
        historial.setEstadoAnterior(null);
        historial.setEstadoNuevo(estadoInicial);
        historial.setResponsableAnteriorId(null);
        historial.setResponsableNuevoId(responsableId);
        historial.setActorId(actorId);
        historial.setObservaciones(
                "Registro inicial del incidente."
        );

        historialRepository.save(historial);
    }

    /**
     * Edita la descripción y la prioridad de un incidente existente.
     * El propietario puede editar su incidente y un brigadista activo
     * puede editar incidentes reportados por otros usuarios. La prioridad
     * permite completar la solicitud de asistencia que MS04 crea desde el
     * check-in con la prioridad por defecto.
     */
    @Transactional
    public IncidenteResponse editarIncidente(
            String eventoId,
            UUID incidenteId,
            EditarIncidenteRequest request,
            String usuarioId
    ) {
        validarIdentidad(usuarioId);

        Incidente incidente = incidenteRepository.findById(incidenteId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "El incidente no existe."
                ));

        if (!incidente.getEventoId().equals(eventoId)) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "El incidente no pertenece al evento indicado."
            );
        }

        if (incidente.getEstado() == null
                || "CERRADO".equalsIgnoreCase(
                        incidente.getEstado().getNombre()
                )) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "No se puede editar un incidente cerrado."
            );
        }

        UsuarioClient.UsuarioExterno usuario =
                usuarioClient.consultarUsuario(usuarioId);

        validarUsuarioExistenteYActivo(usuario);

        if (!Permisos.tieneAlguno(Permisos.INCIDENTE_ACTUALIZAR, Permisos.INCIDENTE_REPORTAR)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "El usuario no tiene permisos para editar incidentes."
            );
        }

        boolean esPropietario =
                incidente.getReportanteId().equals(usuarioId);

        boolean esBrigadista = Permisos.tiene(Permisos.PANEL_VER_PROPIO);

        if (!esPropietario) {

            if (!esBrigadista) {
                throw new ResponseStatusException(
                        HttpStatus.FORBIDDEN,
                        "Solo un brigadista activo puede editar incidentes de otros usuarios."
                );
            }

            validarBrigadistaActivo(usuarioId);
        }

        if (request != null && request.descripcion() != null) {
            incidente.setDescripcion(request.descripcion().trim());
        }

        if (request != null && request.prioridadId() != null) {
            PrioridadIncidente prioridad = prioridadRepository
                    .findById(request.prioridadId())
                    .orElseThrow(() ->
                            new IllegalArgumentException(
                                    "La prioridad seleccionada no existe."
                            )
                    );
            incidente.setPrioridad(prioridad);
        }

        Incidente actualizado = incidenteRepository.save(incidente);

        auditPublisher.publicar(
                "EDITAR_INCIDENTE",
                "INCIDENTE",
                actualizado.getId().toString(),
                eventoId,
                usuarioId,
                "EXITOSO",
                request != null && request.prioridadId() != null
                        ? "Se actualizó la descripción o la prioridad del incidente."
                        : "Se actualizó la descripción del incidente."
        );

        return incidenteMapper.toResponse(actualizado);
    }

    private void validarIdentidad(String usuarioId) {
        if (usuarioId == null || usuarioId.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "No se pudo identificar al usuario autenticado."
            );
        }
    }

    private void validarUsuarioExistenteYActivo(
            UsuarioClient.UsuarioExterno usuario
    ) {
        if (usuario == null) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "El usuario no existe en MS01."
            );
        }

        if (usuario.estado() == null
                || !"ACTIVO".equalsIgnoreCase(usuario.estado())) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "El usuario se encuentra inactivo."
            );
        }
    }

    private void validarPermisosRegistro() {

        if (!Permisos.tiene(Permisos.INCIDENTE_REPORTAR)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "El usuario no tiene permiso para registrar incidentes (ms05:incident:report)."
            );
        }
    }

    private void validarEventoActivo(String eventoId) {
        if (eventoId == null || eventoId.isBlank()) {
            throw new IllegalArgumentException(
                    "El identificador del evento es obligatorio."
            );
        }

        ConfiguracionOperacionEvento configuracion =
                gestionEventoService.obtenerConfiguracion(eventoId);

        if (configuracion == null || !configuracion.isPanelHabilitado()) {
            throw new IllegalStateException(
                    "No se pueden registrar incidentes porque el evento no está en ejecución."
            );
        }
    }

    private UbicacionClient.UbicacionExterna validarUbicacion(
            CrearIncidenteRequest request
    ) {
        UbicacionClient.UbicacionExterna ubicacion =
                ubicacionClient.consultarUbicacion(
                        request.ubicacionId(),
                        request.tipoUbicacion()
                );

        if (ubicacion == null || !ubicacion.activa()) {
            throw new IllegalArgumentException(
                    "La ubicación no existe o no se encuentra activa."
            );
        }

        return ubicacion;
    }

    private void validarBrigadistaActivo(String usuarioId) {
        Brigadista brigadista = brigadistaRepository
                .findByUsuarioIdExterno(usuarioId)
                .orElseThrow(() ->
                        new ResponseStatusException(
                                HttpStatus.FORBIDDEN,
                                "El usuario no está registrado como brigadista en MS05."
                        )
                );

        if (brigadista.getEstado() == null
                || !"ACTIVO".equalsIgnoreCase(
                        brigadista.getEstado().getNombre()
                )) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "El brigadista debe estar activo para realizar esta operación."
            );
        }
    }

    /**
     * Busca un brigadista con asignación vigente para el evento y ubicación.
     * La ubicación se compara por su identificador, como lo hacen la consulta de incidentes y la autorización de
     * atención; el tipo de ubicación no descarta la asignación.
     * Comprueba que esté activo en MS05 y que MS01 confirme su rol y estado.
     *
     * @return identificador externo del brigadista o null si no hay uno válido.
     */
    private String seleccionarBrigadistaResponsable(
            String eventoId,
            String ubicacionId
    ) {
        var asignaciones = asignacionRepository
                .findByEventoIdAndEstado_Nombre(eventoId, "VIGENTE");

        for (AsignacionBrigadista asignacion : asignaciones) {

            if (asignacion.getUbicacionId() == null
                    || !ubicacionId.equals(asignacion.getUbicacionId())) {
                continue;
            }

            String brigadistaId = asignacion.getBrigadistaId();

            if (brigadistaId == null || brigadistaId.isBlank()) {
                continue;
            }

            Brigadista brigadista = brigadistaRepository
                    .findByUsuarioIdExterno(brigadistaId)
                    .orElse(null);

            if (brigadista == null
                    || brigadista.getEstado() == null
                    || !"ACTIVO".equalsIgnoreCase(
                            brigadista.getEstado().getNombre()
                    )) {
                continue;
            }

            UsuarioClient.UsuarioExterno usuario =
                    usuarioClient.consultarUsuario(brigadistaId);

            if (usuario == null
                    || usuario.estado() == null
                    || !"ACTIVO".equalsIgnoreCase(usuario.estado())) {
                continue;
            }

            Set<String> roles = usuario.roles() == null
                    ? Set.of()
                    : usuario.roles().stream()
                            .filter(rol -> rol != null && !rol.isBlank())
                            .map(rol -> rol.trim().toUpperCase(Locale.ROOT))
                            .collect(Collectors.toSet());

            if (roles.contains("BRIGADISTA")) {
                return brigadistaId;
            }
        }

        return null;
    }
}