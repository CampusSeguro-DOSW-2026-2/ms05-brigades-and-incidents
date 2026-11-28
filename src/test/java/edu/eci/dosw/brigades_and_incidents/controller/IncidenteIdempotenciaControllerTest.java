package edu.eci.dosw.brigades_and_incidents.controller;

import edu.eci.dosw.brigades_and_incidents.dto.IncidenteResponse;
import edu.eci.dosw.brigades_and_incidents.security.SecurityConfig;
import edu.eci.dosw.brigades_and_incidents.service.ConsultaIncidentesService;
import edu.eci.dosw.brigades_and_incidents.service.IncidenteService;
import edu.eci.dosw.brigades_and_incidents.support.PermisosPrueba;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Contrato del registro de incidentes: la cabecera opcional {@code Idempotency-Key} viaja al servicio, que decide si
 * devuelve el incidente ya creado o registra uno nuevo (RF-BEI-04).
 */
@Import(SecurityConfig.class)
@WebMvcTest(IncidenteController.class)
class IncidenteIdempotenciaControllerTest {

    private static final String URL = "/api/v1/incidentes/eventos/EVT-1";
    private static final String USUARIO_ID = "usuario-1";
    private static final String LLAVE = "0b6f6a7e-6f1b-4a0c-9c1e-2f5d8a1b7c30";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private IncidenteService incidenteService;

    @MockitoBean
    private ConsultaIncidentesService consultaIncidentesService;

    @Test
    void reenviaLaCabeceraDeIdempotenciaAlServicio() throws Exception {

        UUID id = UUID.randomUUID();
        when(incidenteService.registrarIncidente(eq("EVT-1"), any(), eq(USUARIO_ID), eq(LLAVE)))
                .thenReturn(respuesta(id));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-User-Id", USUARIO_ID)
                        .header("X-User-Permission", PermisosPrueba.cabecera("ESTUDIANTE"))
                        .header("Idempotency-Key", LLAVE)
                        .content(cuerpo()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idIncidente").value(id.toString()));

        verify(incidenteService).registrarIncidente(eq("EVT-1"), any(), eq(USUARIO_ID), eq(LLAVE));
    }

    @Test
    void sinCabeceraElServicioDecideComoAntes() throws Exception {

        when(incidenteService.registrarIncidente(eq("EVT-1"), any(), eq(USUARIO_ID), isNull()))
                .thenReturn(respuesta(UUID.randomUUID()));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-User-Id", USUARIO_ID)
                        .header("X-User-Permission", PermisosPrueba.cabecera("ESTUDIANTE"))
                        .content(cuerpo()))
                .andExpect(status().isOk());

        verify(incidenteService).registrarIncidente(eq("EVT-1"), any(), eq(USUARIO_ID), isNull());
    }

    private static IncidenteResponse respuesta(UUID id) {
        return new IncidenteResponse(
                id, "EVT-1", "Daniel García", USUARIO_ID, "EDIF-001", "EDIFICIO",
                "EMERGENCIA", "REPORTADO", "Solicitud de ayuda.", OffsetDateTime.now());
    }

    private static String cuerpo() {
        return """
                {
                  "prioridadId": 1,
                  "ubicacionId": "EDIF-001",
                  "tipoUbicacion": "EDIFICIO",
                  "descripcion": "Solicitud de ayuda."
                }
                """;
    }
}
