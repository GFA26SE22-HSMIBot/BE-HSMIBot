# HSMIBot — Project Context

## 1. Project Overview

**Project name:** HSMIBot — Smart Home Inspection Robot

HSMIBot is a smart-home robot system designed to monitor and inspect a house autonomously. The system combines a physical robot, robotics software, a backend server, a web frontend, and a database.

The main goal is to allow the homeowner to monitor the robot, manage house maps, configure patrol workflows, inspect specific locations, and receive alerts when abnormal events are detected.

The system is designed for a robot operating on a single floor at a time. The data model supports multiple maps/floors for future expansion.

## 2. Main Functionalities

The system includes the following core functions:

1. **House Mapping and Navigation**

&#x20;  - Build and display house maps.

&#x20;  - Track the robot's current position on the active map.

&#x20;  - Support navigation to configured locations.

&#x20;  - Manage saved maps and map metadata.

2. **Autonomous Security Patrol**

&#x20;  - Configure patrol routes, waypoints, and zones.

&#x20;  - Execute predefined patrol workflows.

&#x20;  - Track execution progress and results.

3. **Intrusion and Unknown Person Detection**

&#x20;  - Recognize registered family members.

&#x20;  - Detect unknown people.

&#x20;  - Generate alerts and associate relevant evidence with incidents.

4. **Fire Hazard Detection**

&#x20;  - Monitor smoke and temperature sensors.

&#x20;  - Detect potential fire-related abnormalities.

&#x20;  - Generate alerts and record incident evidence.

5. **Remote Monitoring and Inspection**

&#x20;  - Display robot status and camera streams.

&#x20;  - Allow users to request inspection of a location.

&#x20;  - Show mission status and incident history.

6. **Voice and Text Commands**

&#x20;  - Receive user commands.

&#x20;  - Convert supported commands into robot actions or workflows.

&#x20;  - Report execution status and errors.

## 3. System Architecture

The system contains four main layers.

### A. Robot and Hardware Layer

The physical robot is based on Raspberry Pi 5 and may include:

- RPLidar A1M8 for distance scanning and mapping.

- Camera for video streaming and visual detection.

- IMU, encoders, and motor drivers for movement.

- Smoke and temperature sensors for hazard detection.

- Additional sensors for obstacle detection.

Hardware availability and exact interfaces must be verified against the actual implementation.

### B. Robotics Software Layer

**Primary technologies:** Ubuntu, ROS 2 Jazzy, SLAM Toolbox, Nav2, TF, and Python/C++ ROS nodes.

Responsibilities:

- Receive sensor data.

- Build maps and localize the robot.

- Plan and execute navigation.

- Publish robot position, sensor readings, and status.

- Provide interfaces for web monitoring and robot commands.

Important ROS concepts:

- `/scan`: LiDAR scan data.

- `/map`: occupancy grid map, typically `nav_msgs/msg/OccupancyGrid`.

- TF: coordinate transformations between frames such as `map`, `odom`, `base_link`, and `laser`.

- `/robot_pose`: a possible project-defined topic for publishing the robot pose in the map frame; verify whether it exists before using it.

Do not assume that every topic or node listed here has already been implemented.

### C. Backend Layer

**Primary technology:** Java, Spring Boot, Spring Data JPA, and REST APIs.

Responsibilities:

- User authentication and authorization.

- House and member management.

- Map metadata, zones, endpoints, and endpoint groups.

- Workflow and mission management.

- Robot status and monitoring data.

- Alerts, recipients, media, and event history.

- Scheduling and configuration.

- Database persistence and business rules.

The backend is responsible for business logic and persistent application data. Robotics-specific operations should remain in the ROS layer unless the existing implementation explicitly assigns them elsewhere.

### D. Frontend Layer

**Primary technology:** Web frontend using React, with Canvas or a suitable map-rendering library.

Responsibilities:

- Display the dashboard and robot status.

- Display live maps and robot position.

- Select and view saved maps.

- Manage zones, endpoints, workflows, and schedules.

- Display camera streams, alerts, and mission history.

- Send commands through the appropriate backend or robotics interface.

For live ROS visualization, the frontend may connect to `rosbridge_suite` through WebSocket and use `roslibjs`.

The frontend may separately call Spring Boot REST APIs to retrieve saved map metadata and other application data.

## 4. Real-Time Map Integration

The live map feature has two separate data paths.

**Path 1 — Live robotics data**

ROS 2 nodes → `rosbridge_suite` → WebSocket → `roslibjs` → Frontend map viewer.

This path is used for live ROS topics, such as `/map` and robot pose.

**Path 2 — Persistent application data**

Frontend → Spring Boot REST API → Database or map file storage.

This path is used for saved map metadata, floor selection, zones, endpoints, and access control.

Important rules:

- Do not route every live ROS map message through Spring Boot unless the architecture specifically requires it.

- Store large map files in file/object storage or another appropriate storage location; store their metadata and references in the database.

- The robot's active map must correspond to its actual localization state.

- Selecting another floor in the UI does not physically move the robot or automatically change its localization.

- Verify the existing ROS topics, frame IDs, message types, and WebSocket configuration before implementing map visualization.

## 5. Main Domain Concepts

The project uses the following conceptual entities. Check the actual ERD and source code before assuming exact table or field names.

- **ACCOUNT:** User account and authentication identity.

- **HOUSE:** A house managed by the system.

- **HOUSE_MEMBER:** Membership and house-specific permissions.

- **ROBOT:** Robot configuration and current operational state.

- **MAP:** Saved map metadata, associated with a house and potentially a floor.

- **ZONE:** A configured area on a map, such as a restricted or patrol area.

- **ENDPOINT:** A configured location or waypoint on a map.

- **ENDPOINT_GROUP:** A group of endpoints used for organized route or patrol configuration.

- **WORKFLOW:** A reusable definition of a sequence of operations.

- **TASK_STEP:** A configured step within a workflow.

- **MISSION:** One execution instance of a workflow.

- **MISSION_STEP:** Execution details and results for a mission step.

- **MISSION_EVENT:** Important events that occur during mission execution.

- **SCHEDULE:** Configuration for scheduled execution.

- **SENSOR_THRESHOLD:** Configurable thresholds for sensor-related conditions.

- **TELEMETRY:** Robot operational measurements and status data.

- **ALERT:** An alert generated by the system.

- **ALERT_RECIPIENT:** Users or members who should receive an alert.

- **MEDIA:** References to images, videos, or other evidence.

- **FACE_PROFILE:** Face-recognition profile associated with a house member.

- **AWAY_MODE:** Configuration for security behavior when the house is in away mode.

This list describes domain concepts, not a guarantee that every entity is implemented or that the schema uses these exact names.

## 6. Authorization Rules

- A user account can participate in multiple houses.

- House-specific roles belong to the membership relationship, not necessarily to the global account.

- A role such as `OWNER`, `ADMIN`, or `MEMBER` determines permissions within the relevant house.

- Every house-scoped operation must validate that the authenticated account has permission to access the specified house and its resources.

- Do not authorize access based only on a client-supplied `houseId`, `mapId`, or `robotId`.

- If the project has system-wide administrators, distinguish their privileges from house-level roles.

## 7. Workflow and Mission Rules

- A workflow is a reusable definition.

- A mission represents one execution of a workflow.

- Workflow steps describe configured operations; mission steps record the execution of those operations.

- Step inputs and outputs should follow the project's existing workflow execution design.

- Runtime values may be held in an execution context, such as a `WorkflowContext`, when appropriate.

- Do not assume that a global variable is shared across every workflow. Follow the actual scope and implementation rules.

- Validate endpoint references and step types according to existing business constraints.

- Preserve mission status, execution results, and important events according to the existing data model.

## 8. Development Principles

When implementing any feature:

1. Inspect the repository and identify the actual modules, packages, conventions, and dependencies.

2. Read relevant entities, DTOs, repositories, services, controllers, and frontend components before changing code.

3. Reuse the existing architecture and naming conventions.

4. Keep business logic in the appropriate service layer instead of putting it entirely in controllers.

5. Validate user input and enforce authorization on the backend.

6. Use DTOs for API request and response contracts where consistent with the project.

7. Handle errors and invalid states explicitly.

8. Avoid unnecessary schema changes, duplicated logic, and unrelated refactoring.

9. Add or update tests for the changed functionality.

10. Update API documentation or project documentation when necessary.

Do not invent existing endpoints, fields, ROS topics, environment variables, or services. Verify them in the repository first.

## 9. Important Implementation Constraints

- The robot currently operates on one floor at a time.

- Saved maps and map metadata are application data; the live occupancy grid and robot pose are robotics data.

- ROS topic availability depends on the actual running nodes and ROS configuration.

- A WebSocket connection to `rosbridge` does not guarantee that the bridge can see every robot topic.

- Do not expose an unauthenticated ROS command interface to the public Internet.

- Do not assume a sensor, camera, detector, or hardware component is operational until verified.

- Preserve backward compatibility with existing APIs and database data where possible.

## 10. Instructions for the Agent

You will receive a specific feature request after this context.

Before implementing it:

1. Summarize your understanding of the requested feature.

2. Identify the affected modules and data flow.

3. Inspect the existing code and relevant schema.

4. Identify assumptions, missing information, and potential integration risks.

5. Propose a small implementation plan.

6. Implement only the requested scope.

7. Run relevant tests or checks and report the actual results.

8. Summarize modified files, API/database changes, test results, and any remaining work.

If a requirement conflicts with the current implementation, explain the conflict and recommend a solution instead of silently inventing a new architecture.

**Important:** This document provides project-level context. The actual source code, ERD, configuration, and explicit feature requirements take precedence over assumptions in this document.