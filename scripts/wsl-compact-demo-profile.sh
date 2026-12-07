# Shared simulator profile for the standard compact demo launcher.
export FAST_DEMO_MODE=1 FAST_DEMO_LIDAR_ENABLED=0
export REALISTIC_FLIGHT=1 GPS_TARGET_REAL_FLIGHT=1
export CONTROL_MOVE_SPEED_M_S=220 CONTROL_VERTICAL_SPEED_M_S=80
export PX4_SPEED_LIMIT_M_S=220 GPS_ROUTE_EXPECTED_SPEED_M_S=220
export GZ_MODEL_NAME=x500_mono_cam_down_0
export CAMERA_DEFAULT_VIEW=FRONT CAMERA_LEGACY_DOWN_SENSOR_ENABLED=0
export GAZEBO_CAMERA_DOWN_TOPIC="/world/forest_monitoring_compact/model/${GZ_MODEL_NAME}/link/camera_link/sensor/camera_down/image"
export GAZEBO_CAMERA_FRONT_TOPIC="/world/forest_monitoring_compact/model/${GZ_MODEL_NAME}/link/camera_link/sensor/camera_front/image"
export GAZEBO_CAMERA_TOPIC="$GAZEBO_CAMERA_DOWN_TOPIC"
