#include <gtest/gtest.h>
#include <string>

namespace nd { const char* version(); }

TEST(Smoke, Runs) { EXPECT_EQ(std::string(nd::version()), "0.1.0"); }
