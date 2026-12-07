# Shared simulator profile for the standard compact demo launcher.
export FAST_DEMO_MODE=1 FAST_DEMO_LIDAR_ENABLED=1
export REALISTIC_FLIGHT=1 GPS_TARGET_REAL_FLIGHT=1
# Physical PX4 flight with a faster, repeatable presentation profile (~4 minutes
# for the construction orbit at 60 m). These values apply only to this simulator.
export CONTROL_MOVE_SPEED_M_S=26 CONTROL_VERTICAL_SPEED_M_S=5
export PX4_SPEED_LIMIT_M_S=26 GPS_ROUTE_EXPECTED_SPEED_M_S=26
export REAL_MAX_XY_SPEED_M_S=26 REAL_CLIMB_SPEED_M_S=5 REAL_DESCENT_SPEED_M_S=4
export REAL_LAND_SPEED_M_S=2.5 REAL_ACC_HOR_M_S2=6
export AUTO_PLAN_MAX_SPEED_M_S=26 AUTO_PLAN_VERTICAL_MAX_SPEED_M_S=5
export AUTO_PLAN_VERTICAL_GAIN=0.7 AUTO_PLAN_ALTITUDE_TOLERANCE_M=1.5
export AUTO_PLAN_HORIZONTAL_ACCEL_M_S2=6 AUTO_PLAN_DECEL_M_S2=4 AUTO_PLAN_APPROACH_GAIN=0.8
export AUTO_PLAN_SETPOINT_SMOOTHING=0.5 AUTO_PLAN_MEDIA_SETTLE_S=1.0
export GZ_MODEL_NAME=x500_mono_cam_down_0
export CAMERA_DEFAULT_VIEW=FRONT CAMERA_LEGACY_DOWN_SENSOR_ENABLED=0
# CameraJoint rotates around +Y and is limited to [0, pi/2] in this model.
export CAMERA_FRONT_JOINT_POSITION_RAD=0 CAMERA_DOWN_JOINT_POSITION_RAD=1.57079632679
export CAMERA_STABILIZE_WORLD=1
export SIM_CAMERA_CAPTURE_ENHANCE=1 CAMERA_CAPTURE_JPEG_QUALITY=95
export GAZEBO_CAMERA_DOWN_TOPIC="/world/forest_monitoring_compact/model/${GZ_MODEL_NAME}/link/camera_link/sensor/camera_down/image"
export GAZEBO_CAMERA_FRONT_TOPIC="/world/forest_monitoring_compact/model/${GZ_MODEL_NAME}/link/camera_link/sensor/camera_front/image"
export GAZEBO_CAMERA_VIDEO_TOPIC="/world/forest_monitoring_compact/model/${GZ_MODEL_NAME}/link/camera_link/sensor/camera_video/image"
export GAZEBO_CAMERA_TOPIC="$GAZEBO_CAMERA_DOWN_TOPIC"
